package local.queue;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.file.*;
final class Database {
    static EmbeddedPostgres open(Path path) throws Exception {
        Path root=Path.of("").toAbsolutePath();
        Path alias=Path.of(System.getenv().getOrDefault("RQ_NATIVE_ROOT",root.toString()));
        if(!Files.isSameFile(root,alias)) throw new IllegalArgumentException("Invalid native root");
        var bin=Files.createDirectories(alias.resolve(".runtime/pgbin"));
        path=alias.resolve(root.relativize(path.toAbsolutePath()));
        return EmbeddedPostgres.builder().setOverrideWorkingDirectory(bin.toFile())
            .setDataDirectory(path.toAbsolutePath()).setCleanDataDirectory(false)
            .setServerConfig("listen_addresses","127.0.0.1")
            .setServerConfig("fsync","on").setServerConfig("synchronous_commit","on")
            .setServerConfig("full_page_writes","on").start();
    }
}
