package local.queue;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static local.queue.QueueStore.*;
import static org.junit.jupiter.api.Assertions.*;

class DiagnosticsTest {
    static EmbeddedPostgres pg;
    static QueueStore q;

    @BeforeAll static void open()throws Exception{
        pg=Database.open(Files.createTempDirectory(Path.of("target"),"pressure-").toAbsolutePath());
        q=new QueueStore(pg.getPostgresDatabase());
    }
    @AfterAll static void close()throws Exception{if(pg!=null)pg.close();}

    UUID submit(String tenant,int priority){
        var id=UUID.randomUUID();
        assertTrue(q.submit(new Job(id,tenant,"test",priority,0)));
        return id;
    }
    @Test void globalPressureIsIndependentOfFilteredPage(){
        q.tx.executeWithoutResult(tx->{
            tx.setRollbackOnly();
            q.db.execute("""
                INSERT INTO tenants(name) VALUES ('Hot'),('hot');
                INSERT INTO jobs(id,tenant,body,priority,delay_seconds,due)
                    SELECT gen_random_uuid(),'Hot','work',1,0,now()-interval '90 seconds'
                    FROM generate_series(1,125);
                INSERT INTO jobs(id,tenant,body,priority,delay_seconds,due,state,attempt,fence) VALUES
                  (gen_random_uuid(),'hot','retry',3,0,now()+interval '30 seconds','ready',2,2),
                  (gen_random_uuid(),'hot','lease',3,0,now()+interval '12 seconds','leased',1,1),
                  (gen_random_uuid(),'hot','timeout',3,0,now()-interval '1 second','leased',3,3),
                  (gen_random_uuid(),'hot','last',3,0,now()-interval '5 minutes','leased',4,4),
                  (gen_random_uuid(),'hot','bad',3,0,now(),'poison',4,4)
                """);
            q.pause(true);
            var view=q.snapshot("Hot","readyNow",120,10);
            assertEquals(125L,view.get("matched"));
            var rows=(List<?>)view.get("jobs");
            assertEquals(5,rows.size());
            var first=(Map<?,?>)rows.getFirst();
            assertEquals(4,first.get("effective_priority"));
            assertEquals(90000L,first.get("wait_ms"));
            var p=(Map<?,?>)view.get("pressure");
            assertEquals(130L,p.get("total"));
            assertEquals(125L,p.get("readyNow"));
            assertEquals(125L,p.get("aged"));
            assertEquals(126L,p.get("eligible"));
            assertEquals(2L,p.get("expiredLeases"));
            for(var key:List.of("leased","exhausted","poison","retries","delayed"))assertEquals(1L,p.get(key));
            assertEquals(90000L,p.get("oldestWaitingMs"));
            assertEquals(30000L,p.get("nextDueMs"));
            var tenants=(List<?>)view.get("tenants");
            assertEquals(2,tenants.size());
            assertEquals("Hot",((Map<?,?>)tenants.getFirst()).get("tenant"));
            assertEquals(1L,q.snapshot("hot","active",0,10).get("matched"));
            assertEquals(3L,q.snapshot("hot","leased",0,10).get("matched"));
            assertEquals(2L,q.snapshot("hot","expired",0,10).get("matched"));
            assertEquals(130L,q.snapshot().get("matched"));
            assertTrue(view.get("diagnostics").toString().contains("paused"));
        });
    }
    @Test void agingStopsNewWorkJumpingAheadButRespectsTenantTurns(){
        q.tx.executeWithoutResult(tx->{
            tx.setRollbackOnly();
            var old=submit("a",0);
            q.db.update("UPDATE jobs SET due=now()-interval '280 seconds' WHERE id=?",old);
            var high=submit("a",9);
            var other=submit("b",0);
            assertEquals(old,q.claim(60).id());
            assertEquals(other,q.claim(60).id());
            assertEquals(high,q.claim(60).id());
        });
    }
    @Test void staleRedriveCannotResetNewPoisonCycle(){
        q.tx.executeWithoutResult(tx->{
            tx.setRollbackOnly();
            var id=submit("a",3);
            q.db.update("UPDATE jobs SET state='poison',attempt=4,fence=8 WHERE id=?",id);
            assertFalse(q.redrive(id,4L));
            assertEquals("poison",q.db.queryForObject("SELECT state FROM jobs WHERE id=?",String.class,id));
            assertTrue(q.redrive(id,8L));
            assertFalse(q.redrive(id,8L));
            var grant=q.claim(30);
            assertEquals(9L,grant.fence());
            assertEquals(1,grant.attempt());
        });
    }
    @Test void emptyAndInvalidFilters(){
        var p=(Map<?,?>)q.snapshot().get("pressure");
        assertEquals(0L,p.get("eligible"));
        assertNull(p.get("nextDueMs"));
        assertThrows(IllegalArgumentException.class,()->q.snapshot("bad name","",0,10));
        assertThrows(IllegalArgumentException.class,()->q.snapshot("","unknown",0,10));
        assertThrows(IllegalArgumentException.class,()->q.snapshot("","",-1,10));
        assertThrows(IllegalArgumentException.class,()->q.snapshot("","",0,101));
        assertThrows(IllegalArgumentException.class,()->q.redrive(UUID.randomUUID(),-1L));
    }
}
