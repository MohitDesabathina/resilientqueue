package local.queue;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.MediaType;
import local.queue.QueueStore.Job;

class IngressTest {
    @Test void quarantineAckAndFence() throws Exception {
        Path dir=Files.createTempDirectory(Path.of("target"),"ingress-").toAbsolutePath();
        try(var pg=Database.open(dir)){
            var db=new QueueStore(pg.getPostgresDatabase());
            try(var inbox=new Inbox(db)){
                var id=UUID.randomUUID();
                var job=new Job(id,"t","synthetic",4,0);
                String text=inbox.json.writeValueAsString(job);
                String changed=inbox.json.writeValueAsString(new Job(id,"t","changed",4,0));
                for(String body:List.of("null","{",text+" {}",text.replace("\"priority\":4","\"priority\":4.5"),
                        text.replace("\"priority\":4","\"priority\":4,\"priority\":5"),text,text))
                    inbox.client.sendMessage(b->b.queueUrl(inbox.url).messageBody(body));
                var attempts=new AtomicInteger();
                for(int n=0;n<10 && inbox.counters().get("received")<7;n++){
                    inbox.drain(m->{
                        if(m.body().equals(text)){
                            assertEquals(1,db.db.queryForObject("SELECT count(*) FROM jobs",Integer.class));
                            if(attempts.incrementAndGet()==1)throw new IllegalStateException("retry");
                        }
                        inbox.client.deleteMessage(b->b.queueUrl(inbox.url).receiptHandle(m.receiptHandle()));
                    });
                }
                inbox.client.sendMessage(b->b.queueUrl(inbox.url).messageBody(changed));
                inbox.poll();
                var counts=inbox.counters();
                assertEquals(8L,counts.get("received"));
                assertEquals(8L,counts.get("acknowledged"));
                assertEquals(1L,counts.get("created"));
                assertEquals(1L,counts.get("duplicates"));
                assertEquals(5L,counts.get("invalid"));
                assertEquals(1L,counts.get("conflicts"));
                assertEquals(1L,counts.get("ackFailures"));
                assertEquals(1L,counts.get("retries"));
                assertEquals("Online",inbox.status);
                assertEquals(6,inbox.client.receiveMessage(b->b.queueUrl(inbox.rejected)
                    .maxNumberOfMessages(10)).messages().size());

                var api=MockMvcBuilders.standaloneSetup(new Admin(db,inbox)).build();
                for(String body:List.of("null",text+" []",text.replace("\"delaySeconds\":0","\"delaySeconds\":null"),
                        text.replace("\"priority\":4","\"priority\":\"4\"")))
                    api.perform(post("/api/jobs").header("X-Queue","local")
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
                api.perform(post("/api/jobs").header("X-Queue","local")
                    .contentType(MediaType.APPLICATION_JSON).content(changed)).andExpect(status().isConflict());
                db.db.update("UPDATE jobs SET state='poison', fence=5, attempt=4 WHERE id=?",id);
                api.perform(post("/api/redrive/"+id).header("X-Queue","local")
                    .param("expectedFence","4")).andExpect(status().isConflict());
                api.perform(post("/api/redrive/"+id).header("X-Queue","local")
                    .param("expectedFence","5")).andExpect(status().isOk());
                assertEquals(6,db.claim(30).fence());
            }
        }
    }
}

