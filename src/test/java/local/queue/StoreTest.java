package local.queue;

import java.util.*;
import java.util.concurrent.*;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import local.queue.QueueStore.*;

class StoreTest {
    static EmbeddedPostgres pg;
    static QueueStore q;
    static Path path;
    @BeforeAll static void start() throws Exception {
        path=Files.createTempDirectory(Path.of("target"),"db-").toAbsolutePath();
        open();
    }
    static void open() throws Exception {
        pg=Database.open(path);
        q=new QueueStore(pg.getPostgresDatabase());
    }
    @AfterAll static void stop() throws Exception {if(pg!=null)pg.close();}
    @BeforeEach void reset(){
        q.db.execute("TRUNCATE effects,jobs,tenants");
        q.pause(false);
    }
    Job add(String tenant,int priority,int delay){
        var j=new Job(UUID.randomUUID(),tenant,"one two",priority,delay);
        assertTrue(q.submit(j));
        return j;
    }
    void expire(){ q.db.update("UPDATE jobs SET due=now()-interval '1 second'"); }
    @Test void fairness(){
        var low=add("a",0,0);
        add("a",9,300);
        var high=add("a",8,0);
        var other=add("b",0,0);
        q.pause(true);
        assertNull(q.claim(10));
        q.pause(false);
        for(var j:List.of(high,other,low)) assertEquals(j.id(),q.claim(30).id());
        assertNull(q.claim(10));
    }
    @Test void validation(){
        for(String t:List.of("","a/b","x".repeat(33)))
            assertThrows(IllegalArgumentException.class,()->add(t,0,0));
        assertThrows(IllegalArgumentException.class,()->add("a",10,0));
        assertThrows(IllegalArgumentException.class,()->add("a",0,-1));
        var j=add("a",9,86400);
        assertFalse(q.submit(j));
        assertThrows(Conflict.class,()->q.submit(new Job(j.id(),"a","different",9,86400)));
    }
    @Test void fences(){
        add("a",1,0);
        var old=q.claim(5);
        expire();
        assertFalse(q.resolve(old,false));
        var current=q.claim(5);
        assertTrue(current.fence()>old.fence());
        assertFalse(q.resolve(old,true));
        assertTrue(q.resolve(current,false));
        assertFalse(q.resolve(current,false));
        assertEquals(2,q.db.queryForObject("SELECT words FROM effects",Integer.class));
    }
    @Test void retries(){
        var j=add("a",1,0);
        for(int i=1;i<=4;i++){
            var g=q.claim(30);
            assertEquals(i,g.attempt());
            assertTrue(q.resolve(g,true));
            assertNull(q.claim(30));
            expire();
        }
        assertNull(q.claim(30));
        assertTrue(q.redrive(j.id()));
        assertEquals(5,q.claim(10).fence());
    }
    @Test void rollback(){
        add("a",1,0);
        var g=q.claim(30);
        q.db.execute("ALTER TABLE effects ADD CONSTRAINT fault CHECK(false)");
        try {assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->q.resolve(g,false));}
        finally {q.db.execute("ALTER TABLE effects DROP CONSTRAINT fault");}
        assertTrue(q.resolve(g,false));
    }
    @Test void race() throws Exception {
        add("a",1,0);
        try(var pool=Executors.newFixedThreadPool(8)){
            List<Future<Grant>> results=new ArrayList<>();
            for(int i=0;i<16;i++) results.add(pool.submit(()->q.claim(30)));
            int n=0;
            for(var r:results) if(r.get()!=null)n++;
            assertEquals(1,n);
        }
    }
    @Test void restart() throws Exception {
        var j=add("a",1,0);
        pg.close();
        open();
        assertEquals(j.id(),q.claim(30).id());
    }
    @Test void sqs() throws Exception {
        try(var inbox=new Inbox(q)){
            UUID id=UUID.randomUUID();
            String message=inbox.json.writeValueAsString(new Job(id,"viaSqs","hello",5,0));
            for(String body:List.of(message,message,"{bad")){
                inbox.client.sendMessage(b->b.queueUrl(inbox.url).messageBody(body));
                inbox.poll();
                assertEquals("Online",inbox.status);
            }
            assertEquals(id,q.claim(30).id());
            assertNull(q.claim(10));
            assertEquals(1,inbox.client.receiveMessage(b->b.queueUrl(inbox.rejected)).messages().size());
        }
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="full",matches="true")
    void benchmark() throws Exception {
        q.db.execute("""
            INSERT INTO tenants(name) SELECT 't'||i FROM generate_series(0,49)i;
            INSERT INTO jobs(id,tenant,priority,body,delay_seconds,due)
            SELECT gen_random_uuid(),'t'||(i%50),(i/50)%10,repeat('sample ',40),0,now()
            FROM generate_series(1,10000)i
            """);
        var raw=new ArrayList<String>();
        raw.add("grant_ns");
        for(int i=0;i<220;i++){
            long start=System.nanoTime();
            var g=q.claim(30);
            long elapsed=System.nanoTime()-start;
            assertTrue(q.resolve(g,false));
            if(i>=20) raw.add(Long.toString(elapsed));
        }
        Files.write(Path.of("target","grant.csv"),raw);
    }
    @Test void lockedRow() {
        var first=add("a",9,0);
        var second=add("a",1,0);
        q.tx.executeWithoutResult(s->{
            q.db.queryForList("SELECT id FROM jobs WHERE id=? FOR UPDATE",first.id());
            var claim=CompletableFuture.supplyAsync(()->q.claim(20)).orTimeout(3,TimeUnit.SECONDS).join();
            assertEquals(second.id(),claim.id());
        });
        assertEquals(first.id(),q.claim(20).id());
    }
    @Test void abandoned(){
        var job=add("a",1,0);
        for(int i=1;i<=4;i++){assertEquals(i,q.claim(10).attempt());expire();}
        assertNull(q.claim(10));
        assertTrue(q.redrive(job.id()));
    }
}
