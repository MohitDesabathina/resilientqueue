package local.queue;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;
import org.elasticmq.rest.sqs.*;
import org.springframework.scheduling.annotation.Scheduled;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

final class Inbox implements AutoCloseable {
    final SQSRestServer server;
    final SqsClient client;
    final String url;
    final String rejected;
    final QueueStore store;
    final JsonMapper json=JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    volatile String status="Online";
    private long received,created,duplicates,invalid,conflicts,acknowledged,retries,ackFailures;
    private volatile Map<String,Long> counters=counts();

    Inbox(QueueStore store){
        this.store=store;
        server=SQSRestServerBuilder.withInterface("127.0.0.1").withDynamicPort().start();
        SqsClient opened=null;
        try {
            int port=server.waitUntilStarted().localAddress().getPort();
            opened=SqsClient.builder().endpointOverride(URI.create("http://127.0.0.1:"+port))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local","local")))
                .overrideConfiguration(c->c.apiCallTimeout(Duration.ofSeconds(8)))
                .region(Region.US_EAST_1).build();
            client=opened;
            url=client.createQueue(b->b.queueName("jobs")).queueUrl();
            rejected=client.createQueue(b->b.queueName("invalid")).queueUrl();
        } catch(RuntimeException | Error e){
            try {if(opened!=null)opened.close();} finally {server.stopAndWait();}
            throw e;
        }
    }

    private Map<String,Long> counts(){
        return Map.of("received",received,"created",created,"duplicates",duplicates,
            "invalid",invalid,"conflicts",conflicts,"acknowledged",acknowledged,
            "retries",retries,"ackFailures",ackFailures);
    }
    Map<String,Long> counters(){return counters;}

    // HTTP and SQS use one strict wire format. In particular, no coercion of
    // fractions or numeric strings, and no implicit zero for a missing field.
    QueueStore.Job parse(String text){
        if(text==null || text.length()>65536) throw new IllegalArgumentException();
        Object value=json.readValue(text,Object.class);
        if(!(value instanceof Map<?,?> fields) || fields.size()!=5
            || !(fields.get("id") instanceof String id)
            || !(fields.get("tenant") instanceof String tenant)
            || !(fields.get("body") instanceof String body)
            || !(fields.get("priority") instanceof Integer priority)
            || !(fields.get("delaySeconds") instanceof Integer delay)
            || !StandardCharsets.UTF_8.newEncoder().canEncode(body))
            throw new IllegalArgumentException();
        UUID key=UUID.fromString(id);
        if(!key.toString().equalsIgnoreCase(id))throw new IllegalArgumentException();
        return new QueueStore.Job(key,tenant,body,priority,delay);
    }

    private void ingest(Message message){
        QueueStore.Job job;
        try {job=parse(message.body());}
        catch(tools.jackson.core.JacksonException | IllegalArgumentException e){
            client.sendMessage(b->b.queueUrl(rejected).messageBody(message.body()));
            invalid++;
            return;
        }
        try {
            if(store.submit(job)) created++;
            else duplicates++;
        }catch(QueueStore.Conflict e){
            client.sendMessage(b->b.queueUrl(rejected).messageBody(message.body()));
            conflicts++;
        }
    }

    @Scheduled(fixedDelay=1000)
    void poll(){
        drain(m->client.deleteMessage(b->b.queueUrl(url).receiptHandle(m.receiptHandle())));
    }

    // Retry only the acknowledgment after commit or a successful quarantine.
    // Lost acknowledgments may still redeliver: PostgreSQL deduplicates by ID.
    synchronized void drain(Consumer<Message> acknowledge){
        boolean healthy=true;
        try {
            for(var m:client.receiveMessage(b->b.queueUrl(url).maxNumberOfMessages(10)).messages()){
                received++;
                try {
                    ingest(m);
                    try {acknowledge.accept(m);}
                    catch(RuntimeException first){
                        ackFailures++;
                        retries++;
                        try {acknowledge.accept(m);}
                        catch(RuntimeException second){ackFailures++; throw second;}
                    }
                    acknowledged++;
                }catch(RuntimeException failed){
                    healthy=false;
                    retries++;
                    // Leave the message for redelivery; never block the rest of the batch.
                }
            }
        }catch(RuntimeException failed){
            healthy=false;
            retries++;
        }finally{
            status=healthy?"Online":"Retrying";
            counters=counts();
        }
    }

    public synchronized void close(){try{client.close();}finally{server.stopAndWait();}}
}

