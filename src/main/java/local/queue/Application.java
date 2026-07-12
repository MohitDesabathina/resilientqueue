package local.queue;

import com.zaxxer.hikari.*;
import java.nio.file.*;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import jakarta.servlet.http.HttpServletRequest;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

@SpringBootApplication
@EnableScheduling
public class Application {
    public static void main(String[] args) throws Exception { var context=SpringApplication.run(Application.class,args);
        if(Boolean.getBoolean("queue.probe")){
            try(context){
                var web=(org.springframework.boot.web.server.context.WebServerApplicationContext)context;
                Path signal=Path.of(".runtime","probe-"+testId()+"-"+ProcessHandle.current().pid());
                Files.writeString(signal,Integer.toString(web.getWebServer().getPort()),StandardOpenOption.CREATE_NEW);
                for(int i=0;i<1200 && !Files.exists(Path.of(signal+".stop"));i++) Thread.sleep(100);
            }
        } }

    static String testId(){
        var id=System.getProperty("queue.testId","");
        if(!id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException();
        return id;
    }
    @Bean EmbeddedPostgres postgres() throws Exception {
        return Database.open(Path.of(".runtime",Boolean.getBoolean("queue.probe")?"test-"+testId():"data"));
    }
    @Bean HikariDataSource dataSource(EmbeddedPostgres pg) {
        var config=new HikariConfig();
        config.setDataSource(pg.getPostgresDatabase());
        config.setMaximumPoolSize(8);
        config.setConnectionTimeout(3000);
        return new HikariDataSource(config);
    }
    @Bean org.springframework.web.filter.OncePerRequestFilter localOnly(){
        return new org.springframework.web.filter.OncePerRequestFilter(){
            @Override protected void doFilterInternal(HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, jakarta.servlet.FilterChain chain)
                    throws IOException, jakarta.servlet.ServletException {
                response.setHeader("Cache-Control","no-store");
                response.setHeader("X-Content-Type-Options","nosniff");
                response.setHeader("Referrer-Policy","no-referrer");
                response.setHeader("X-Frame-Options","DENY");
                String host=request.getServerName();
                if(!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host)){
                    response.setStatus(403);
                    return;
                }
                chain.doFilter(request,response);
            }
        };
    }
    @Bean QueueStore store(DataSource ds) {return new QueueStore(ds);}
    @Bean Inbox inbox(QueueStore store) {return new Inbox(store);}
}

@RestController
@RequestMapping("/api")
class Admin {
    final QueueStore q;
    final Inbox inbox;
    Admin(QueueStore q,Inbox inbox){this.q=q; this.inbox=inbox;}

    @GetMapping Map<String,Object> snapshot(@RequestParam(defaultValue="") String tenant,
            @RequestParam(defaultValue="") String state,@RequestParam(defaultValue="0") int offset,
            @RequestParam(defaultValue="100") int limit){
        var result=new HashMap<>(q.snapshot(tenant,state,offset,limit));
        result.put("inbox",inbox.url);
        result.put("broker",inbox.status);
        result.put("ingress",inbox.counters());
        return result;
    }
    @PostMapping(value="/jobs",headers="X-Queue=local",consumes=MediaType.APPLICATION_JSON_VALUE)
    Map<String,Boolean> submit(HttpServletRequest request) throws IOException {
        byte[] raw=request.getInputStream().readNBytes(65537);
        if(raw.length>65536)throw new IllegalArgumentException();
        String text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
        return Map.of("created",q.submit(inbox.parse(text)));
    }
    @PostMapping(value="/pause/{value}",headers="X-Queue=local")
    void pause(@PathVariable String value){
        if(!value.equals("true") && !value.equals("false"))throw new IllegalArgumentException();
        q.pause(Boolean.parseBoolean(value));
    }
    @PostMapping(value="/redrive/{id}",headers="X-Queue=local")
    void redrive(@PathVariable UUID id,@RequestParam(required=false) String expectedFence){
        Long fence=expectedFence==null?null:Long.valueOf(expectedFence);
        if(!q.redrive(id,fence)) throw new QueueStore.Conflict();
    }
    @ExceptionHandler(QueueStore.Conflict.class) @ResponseStatus(HttpStatus.CONFLICT)
    Map<String,String> conflict(){
        return Map.of("detail","Job data or lease state conflicts with this request. Refresh and check the job.");
    }
    @ExceptionHandler({IllegalArgumentException.class,tools.jackson.core.JacksonException.class,
        IOException.class,org.springframework.beans.TypeMismatchException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String,String> invalid(){return Map.of("detail","Invalid job, filter or action parameters.");}

    @ExceptionHandler({org.springframework.dao.DataAccessException.class,
        org.springframework.transaction.TransactionException.class})
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    Map<String,String> unavailable(){return Map.of("detail","Queue storage unavailable. Retry with the same job ID.");}

    @Scheduled(fixedDelay=500)
    void work(){
        var g=q.claim(30);
        if(g!=null) q.resolve(g,g.body().startsWith("!fail"));
    }
}


