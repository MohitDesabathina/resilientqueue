package local.queue;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;

/** A job computes a word count. Only the committed count is exactly once. */
final class QueueStore {
    record Job(UUID id, String tenant, String body, int priority, int delaySeconds) {
        Job {
            if (id == null || tenant == null || !tenant.matches("[A-Za-z0-9_-]{1,32}")
                || body == null || body.isBlank() || body.length() > 4096 || body.contains("\0")
                || priority < 0 || priority > 9 || delaySeconds < 0 || delaySeconds > 86400)
                throw new IllegalArgumentException("Invalid job");
        }
    }
    record Grant(UUID id, long fence, String body, int attempt) {}
    static final class Conflict extends RuntimeException {}
    final JdbcTemplate db;
    final TransactionTemplate tx;
    private final TransactionTemplate reads;
    // Priority accrues only while eligible. Once capped, earlier due times win the tie.
    private static final String PRIORITY = """
        LEAST(9, priority + FLOOR(GREATEST(0, date_part('epoch', observed - due)) / 30))::int
        """;

    QueueStore(DataSource ds) {
        db = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        tx.setTimeout(5);
        reads = new TransactionTemplate(tx.getTransactionManager());
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        tx.executeWithoutResult(s -> {
            serialize();
            db.execute("""
                CREATE SEQUENCE IF NOT EXISTS turns;
                CREATE TABLE IF NOT EXISTS tenants(name text PRIMARY KEY, turn bigint NOT NULL DEFAULT 0);
                CREATE TABLE IF NOT EXISTS jobs(
                  id uuid PRIMARY KEY, tenant text NOT NULL REFERENCES tenants(name), body text NOT NULL,
                  priority int NOT NULL CHECK(priority BETWEEN 0 AND 9), delay_seconds int NOT NULL,
                  created timestamptz NOT NULL DEFAULT clock_timestamp(), due timestamptz NOT NULL,
                  state text NOT NULL DEFAULT 'ready' CHECK(state IN ('ready','leased','done','poison')),
                  fence bigint NOT NULL DEFAULT 0, attempt int NOT NULL DEFAULT 0);
                CREATE INDEX IF NOT EXISTS active ON jobs(due,tenant) WHERE state IN ('leased','ready');
                CREATE INDEX IF NOT EXISTS tenant_turn ON tenants(turn,name);
                CREATE INDEX IF NOT EXISTS tenant_due ON jobs(tenant,due)
                    WHERE state IN ('leased','ready') AND attempt<4;
                CREATE INDEX IF NOT EXISTS recent ON jobs(created DESC);
                CREATE TABLE IF NOT EXISTS effects(id uuid PRIMARY KEY REFERENCES jobs(id), words int NOT NULL);
                CREATE TABLE IF NOT EXISTS settings(singleton boolean PRIMARY KEY CHECK(singleton), paused boolean NOT NULL);
                INSERT INTO settings VALUES (true,false) ON CONFLICT DO NOTHING
                """);
        });
    }

    private void serialize() {
        db.execute("SELECT pg_advisory_xact_lock(393939)");
    }

    boolean submit(Job j) {
        return tx.execute(s -> {
            db.update("INSERT INTO tenants(name) VALUES (?) ON CONFLICT DO NOTHING", j.tenant);
            if (db.update("""
                INSERT INTO jobs(id,tenant,body,priority,delay_seconds,due)
                VALUES (?,?,?,?,?,clock_timestamp()+? * interval '1 second') ON CONFLICT DO NOTHING
                """,j.id,j.tenant,j.body,j.priority,j.delaySeconds,j.delaySeconds)==1) return true;
            if (!db.queryForObject("""
                SELECT tenant=? AND body=? AND priority=? AND delay_seconds=? FROM jobs WHERE id=?
                """,Boolean.class,j.tenant,j.body,j.priority,j.delaySeconds,j.id)) throw new Conflict();
            return false;
        });
    }

    Grant claim(int seconds) {
        if (seconds < 1 || seconds > 600) throw new IllegalArgumentException();
        return tx.execute(s -> {
            serialize();
            if (paused()) return null;
            db.update("UPDATE jobs SET state='poison' WHERE state='leased' AND attempt>=4 AND due<=statement_timestamp()");
            List<Grant> rows = db.query("""
                WITH candidate AS (
                  SELECT chosen.id
                  FROM tenants t
                  CROSS JOIN LATERAL (
                    SELECT id FROM jobs CROSS JOIN (SELECT statement_timestamp() AS observed) instant
                    WHERE tenant=t.name AND state IN ('ready','leased') AND attempt<4 AND due<=observed
                    ORDER BY %s DESC,due,created,id
                    LIMIT 1 FOR UPDATE OF jobs SKIP LOCKED
                  ) chosen
                  ORDER BY t.turn,t.name LIMIT 1
                )
                UPDATE jobs j SET state='leased',attempt=attempt+1,fence=fence+1,
                  due=clock_timestamp()+? * interval '1 second'
                FROM candidate c WHERE j.id=c.id RETURNING j.id,fence,body,attempt
                """.formatted(PRIORITY),(r,i)->new Grant(r.getObject(1,UUID.class),r.getLong(2),r.getString(3),r.getInt(4)),seconds);
            if (rows.isEmpty()) return null;
            var g=rows.getFirst();
            db.update("UPDATE tenants SET turn=nextval('turns') WHERE name=(SELECT tenant FROM jobs WHERE id=?)",g.id);
            return g;
        });
    }

    boolean resolve(Grant g, boolean failed) {
        return tx.execute(s -> {
            var body=db.queryForList("SELECT body FROM jobs WHERE id=? AND fence=? AND state='leased' FOR UPDATE",
                                      String.class,g.id,g.fence);
            if (body.isEmpty()) return false;
            int changed=db.update(failed ? """
                UPDATE jobs SET state=CASE WHEN attempt>=4 THEN 'poison' ELSE 'ready' END,
                 due=clock_timestamp()+power(2,attempt-1)*? * interval '1 second'
                WHERE id=? AND due>clock_timestamp()
                """ : "UPDATE jobs SET state='done' WHERE id=? AND due>clock_timestamp()",
                failed ? new Object[]{ThreadLocalRandom.current().nextDouble(0.5,1.5),g.id} : new Object[]{g.id});
            if (changed==0) return false;
            if (!failed) db.update("INSERT INTO effects VALUES (?,?)",g.id,body.getFirst().strip().split("(?U)\\s+").length);
            return true;
        });
    }

    boolean paused() { return db.queryForObject("SELECT paused FROM settings",Boolean.class); }
    void pause(boolean value) { tx.executeWithoutResult(s->{serialize(); db.update("UPDATE settings SET paused=?",value);}); }
    boolean redrive(UUID id) { return redrive(id,null); }
    boolean redrive(UUID id,Long expectedFence) {
        if(id==null || expectedFence!=null && expectedFence<0)throw new IllegalArgumentException();
        return db.update("""
            UPDATE jobs SET state='ready',due=clock_timestamp(),attempt=0
            WHERE id=? AND state='poison' AND (CAST(? AS bigint) IS NULL OR fence=?)
            """,id,expectedFence,expectedFence)==1;
    }

    // Both queries use the transaction timestamp and the same PostgreSQL snapshot.
    private static final String PHASES = """
        WITH phases AS (
          SELECT id,tenant,state,priority,attempt,fence,created,due,observed,
            CASE WHEN state='ready' THEN CASE WHEN due<=observed THEN 'readyNow' ELSE 'delayed' END
                 WHEN state='leased' THEN CASE WHEN due<=observed THEN 'expired' ELSE 'leased' END
                 ELSE state END AS phase,
            CASE WHEN state IN ('ready','leased') AND due<=observed AND attempt<4 THEN
              FLOOR(date_part('epoch',observed-due)*1000)::bigint ELSE 0 END AS wait_ms,
            CASE WHEN state IN ('ready','leased') AND due<=observed AND attempt<4 THEN
              %s ELSE priority END AS effective_priority
          FROM jobs CROSS JOIN (SELECT transaction_timestamp() AS observed) instant
        )
        """.formatted(PRIORITY);

    private static final String SUMMARY = PHASES + """
        SELECT tenant, count(*) AS total,
          count(*) FILTER (WHERE phase='readyNow') AS "readyNow",
          count(*) FILTER (WHERE phase='delayed') AS delayed,
          count(*) FILTER (WHERE phase='leased') AS leased,
          count(*) FILTER (WHERE phase='expired') AS "expiredLeases",
          count(*) FILTER (WHERE phase='expired' AND attempt>=4) AS exhausted,
          count(*) FILTER (WHERE phase='poison') AS poison,
          count(*) FILTER (WHERE phase='done') AS done,
          count(*) FILTER (WHERE state='ready' AND attempt>0) AS retries,
          count(*) FILTER (WHERE effective_priority>priority) AS aged,
          coalesce(max(wait_ms),0) AS "oldestWaitingMs",
          min(ceil(date_part('epoch',due-observed)*1000)::bigint)
              FILTER (WHERE phase='delayed') AS "nextDueMs",
          count(*) FILTER (WHERE phase IN ('readyNow','expired') AND attempt<4) AS eligible
        FROM phases GROUP BY GROUPING SETS ((),(tenant))
        ORDER BY tenant IS NULL DESC, "oldestWaitingMs" DESC, eligible DESC, tenant
        """;

    private static final Set<String> STATES=Set.of("","ready","leased","done","poison","readyNow","delayed","expired","active");
    Map<String,Object> snapshot(){ return snapshot("","",0,100); }
    Map<String,Object> snapshot(String tenant,String state,int offset,int limit) {
        if(tenant==null || !tenant.isEmpty() && !tenant.matches("[A-Za-z0-9_-]{1,32}")
            || state==null || !STATES.contains(state) || offset<0 || limit<1 || limit>100)
            throw new IllegalArgumentException();
        return reads.execute(s->{
            boolean stopped=paused();
            var asOf=db.queryForObject("SELECT transaction_timestamp()",java.sql.Timestamp.class).toInstant();
            var groups=db.queryForList(SUMMARY);
            var pressure=new LinkedHashMap<>(groups.getFirst());
            pressure.remove("tenant");
            var counts=db.queryForList("SELECT state,count(*) AS total FROM jobs GROUP BY state ORDER BY state");
            String filter=" FROM phases WHERE (?='' OR tenant=?) AND " + switch(state){
                case "" -> "true";
                case "active" -> "phase='leased'";
                case "readyNow","delayed","expired" -> "phase=?";
                default -> "state=?";
            };
            var args=new ArrayList<Object>(List.of(tenant,tenant));
            if(!state.isEmpty()&&!state.equals("active"))args.add(state);
            long matched=db.queryForObject(PHASES+"SELECT count(*)"+filter,Long.class,args.toArray());
            args.add(limit);
            args.add(offset);
            var jobs=db.queryForList(PHASES+"""
                SELECT id,tenant,priority,state,attempt,fence,due::text AS due,words,
                       effective_priority,phase,wait_ms
                FROM (SELECT *"""+filter+" "+"""
                      ORDER BY created DESC,id LIMIT ? OFFSET ?) recent
                LEFT JOIN effects USING(id) ORDER BY created DESC,id
                """,args.toArray());
            return Map.<String,Object>ofEntries(
                Map.entry("paused",stopped),Map.entry("asOf",asOf.toString()),
                Map.entry("jobs",jobs),Map.entry("counts",counts),
                Map.entry("matched",matched),Map.entry("limit",limit),Map.entry("offset",offset),
                Map.entry("pressure",pressure),Map.entry("tenants",groups.subList(1,groups.size())),
                Map.entry("diagnostics",diagnostics(stopped,pressure)));
        });
    }
    private static List<String> diagnostics(boolean paused,Map<String,Object> pressure){
        var advice=new ArrayList<String>();
        if(paused)advice.add("Dispatch is paused. Resume to claim jobs and process expired leases.");
        if((long)pressure.get("exhausted")>0)
            advice.add("Some expired leases reached four attempts. The next active claim moves them to poison.");
        if((long)pressure.get("expiredLeases")>(long)pressure.get("exhausted"))
            advice.add("Reclaim expired leases and check whether workers can finish before their deadlines.");
        if((long)pressure.get("poison")>0)
            advice.add("Inspect poison jobs before redrive. An unchanged !fail payload will fail again.");
        if((long)pressure.get("aged")>0)
            advice.add("Waiting jobs gained priority. Check the tenants with the oldest eligible work.");
        if((long)pressure.get("retries")>0)
            advice.add("Previous attempts failed. Check retry deadlines before submitting replacement jobs.");
        if(advice.isEmpty()){
            if((long)pressure.get("eligible")>0)advice.add("Eligible jobs are waiting for the next claim.");
            else if((long)pressure.get("leased")>0)advice.add("Workers hold active leases. Monitor completion.");
            else if((long)pressure.get("delayed")>0)advice.add("Scheduled jobs are waiting for their due times.");
            else advice.add("No outstanding jobs.");
        }
        return List.copyOf(advice);
    }
}
