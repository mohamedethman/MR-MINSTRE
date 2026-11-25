package win.Domaines.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import win.Domaines.entity.Role;
import win.Domaines.entity.User;
import win.Domaines.repository.RoleRepository;
import win.Domaines.repository.UserRepository;

/**
 * Prepares the database each time the API starts (Hibernate has already created/updated the tables):
 * <ol>
 *   <li><b>Data import</b>: every {@code *.sql} file in {@code app.data-import.dir} is run once, in name
 *       order, inside a transaction. Imported files are recorded in {@code app_data_import}, so a restart
 *       or a new image never imports the same file twice. Use it to load a dump of an existing database.</li>
 *   <li><b>Seed</b>: idempotent reference data ({@code app.seed.sql-path}, comma separated), replayed on
 *       every start when {@code app.seed.enabled=true}.</li>
 *   <li><b>Bootstrap admin</b>: when {@code app.bootstrap-admin.username/password} are set and that user
 *       does not exist yet, it is created with the ADMIN role.</li>
 * </ol>
 */
@Component
public class DatabaseSeedRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DatabaseSeedRunner.class);
    private static final String IMPORT_TABLE = "app_data_import";

    private final JdbcTemplate jdbcTemplate;
    private final ResourceLoader resourceLoader;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${app.data-import.enabled:true}")
    private boolean importEnabled;

    @Value("${app.data-import.dir:./data-import}")
    private String importDir;

    @Value("${app.initial-assets.dir:./initial-data/assets}")
    private String initialAssetsDir;

    @Value("${app.media.storage-path:./assets}")
    private String mediaStoragePath;

    @Value("${app.seed.enabled:true}")
    private boolean seedEnabled;

    @Value("${app.seed.sql-path:file:./config/seed-data.sql}")
    private String seedSqlPaths;

    @Value("${app.bootstrap-admin.username:}")
    private String adminUsername;

    @Value("${app.bootstrap-admin.password:}")
    private String adminPassword;

    public DatabaseSeedRunner(JdbcTemplate jdbcTemplate, ResourceLoader resourceLoader,
                              UserRepository userRepository, RoleRepository roleRepository,
                              PasswordEncoder passwordEncoder) {
        this.jdbcTemplate = jdbcTemplate;
        this.resourceLoader = resourceLoader;
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        DataSource dataSource = jdbcTemplate.getDataSource();
        if (dataSource == null) {
            log.warn("Database preparation skipped: no DataSource available.");
            return;
        }
        if (importEnabled) {
            copyInitialAssets();
            for (String dir : importDir.split(",")) {
                if (!dir.isBlank()) {
                    runDataImports(dataSource, dir.trim());
                }
            }
        }
        if (seedEnabled) {
            runSeeds(dataSource);
        } else {
            log.info("Seed disabled (app.seed.enabled=false).");
        }
        bootstrapAdmin();
    }

    // ---------------------------------------------------------------- initial media files

    /** Copies the media files bundled in the image into the media volume, never overwriting a file. */
    private void copyInitialAssets() {
        Path source = Paths.get(initialAssetsDir).toAbsolutePath().normalize();
        if (!Files.isDirectory(source)) {
            return;
        }
        Path target = Paths.get(mediaStoragePath).toAbsolutePath().normalize();
        int copied = 0;
        try {
            Files.createDirectories(target);
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(source)) {
                for (Path file : stream) {
                    Path destination = target.resolve(file.getFileName().toString());
                    if (Files.isRegularFile(file) && !Files.exists(destination)) {
                        Files.copy(file, destination);
                        copied++;
                    }
                }
            }
            log.info("Initial media: {} file(s) copied from {} to {}.", copied, source, target);
        } catch (IOException e) {
            log.error("Initial media: copy from {} to {} failed: {}", source, target, e.getMessage());
        }
    }

    // ---------------------------------------------------------------- data import (run once per file)

    private void runDataImports(DataSource dataSource, String importDir) {
        Path dir = Paths.get(importDir).toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) {
            log.info("Data import: directory '{}' not found, nothing to import.", dir);
            return;
        }

        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.sql")) {
            stream.forEach(files::add);
        } catch (IOException e) {
            log.error("Data import: cannot read directory '{}': {}", dir, e.getMessage());
            return;
        }
        if (files.isEmpty()) {
            log.info("Data import: no .sql file in '{}'.", dir);
            return;
        }
        files.sort(null);

        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + IMPORT_TABLE + " ("
                + "file_name VARCHAR(255) PRIMARY KEY, "
                + "checksum VARCHAR(64) NOT NULL, "
                + "imported_at TIMESTAMP NOT NULL DEFAULT now())");
        Set<String> done = Set.copyOf(jdbcTemplate.queryForList(
                "SELECT file_name FROM " + IMPORT_TABLE, String.class));

        for (Path file : files) {
            String name = file.getFileName().toString();
            if (done.contains(name)) {
                log.info("Data import: '{}' already imported, skipped.", name);
                continue;
            }
            String checksum = sha256(file);
            log.info("Data import: importing '{}'...", name);
            try (Connection conn = dataSource.getConnection()) {
                boolean autoCommit = conn.getAutoCommit();
                conn.setAutoCommit(false);
                try {
                    ScriptUtils.executeSqlScript(conn, new EncodedResource(jdbcCompatibleScript(file), "UTF-8"));
                    try (var ps = conn.prepareStatement(
                            "INSERT INTO " + IMPORT_TABLE + " (file_name, checksum) VALUES (?, ?)")) {
                        ps.setString(1, name);
                        ps.setString(2, checksum);
                        ps.executeUpdate();
                    }
                    conn.commit();
                    log.info("Data import: '{}' imported.", name);
                } catch (Exception e) {
                    conn.rollback();
                    log.error("Data import: '{}' FAILED and was rolled back; it will be retried on the next start. Cause: {}",
                            name, org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e).getMessage());
                } finally {
                    conn.setAutoCommit(autoCommit);
                }
            } catch (Exception e) {
                log.error("Data import: '{}' could not run: {}", name, e.getMessage());
            }
        }
    }

    /**
     * A pg_dump file is written for psql: drop its psql meta-commands (e.g. {@code \restrict}) and its own
     * BEGIN/COMMIT, so the whole file runs inside the single transaction opened by the importer.
     */
    private static Resource jdbcCompatibleScript(Path file) throws IOException {
        StringBuilder sql = new StringBuilder();
        try (var lines = Files.lines(file, StandardCharsets.UTF_8)) {
            lines.forEach(line -> {
                String trimmed = line.trim();
                if (trimmed.startsWith("\\")
                        || trimmed.equalsIgnoreCase("BEGIN;")
                        || trimmed.equalsIgnoreCase("COMMIT;")) {
                    sql.append('\n');
                } else {
                    sql.append(line).append('\n');
                }
            });
        }
        return new ByteArrayResource(sql.toString().getBytes(StandardCharsets.UTF_8), file.getFileName().toString());
    }

    private static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            return "unknown";
        }
    }

    // ---------------------------------------------------------------- seed (idempotent, every start)

    private void runSeeds(DataSource dataSource) {
        for (String rawPath : seedSqlPaths.split(",")) {
            String path = rawPath.trim();
            if (path.isEmpty()) {
                continue;
            }
            Resource script = resourceLoader.getResource(path);
            if (!script.exists()) {
                log.warn("Seed skipped: SQL script not found at '{}'.", path);
                continue;
            }
            log.info("Running DB seed script from '{}'.", path);
            try {
                ResourceDatabasePopulator populator = new ResourceDatabasePopulator(script);
                populator.setSqlScriptEncoding("UTF-8");
                populator.setSeparator(";");
                populator.setContinueOnError(true);
                populator.execute(dataSource);
                log.info("DB seed '{}' completed.", path);
            } catch (DataAccessException ex) {
                log.warn("DB seed '{}' failed: {}", path, ex.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- first administrator

    private void bootstrapAdmin() {
        if (adminUsername == null || adminUsername.isBlank() || adminPassword == null || adminPassword.isBlank()) {
            return;
        }
        if (userRepository.existsByUsername(adminUsername)) {
            log.info("Bootstrap admin '{}' already exists, left unchanged.", adminUsername);
            return;
        }
        Role adminRole = roleRepository.findByName("ADMIN").orElseGet(() -> {
            Role role = new Role();
            role.setName("ADMIN");
            return roleRepository.save(role);
        });
        User user = new User();
        user.setUsername(adminUsername);
        user.setPassword(passwordEncoder.encode(adminPassword));
        user.getRoles().add(adminRole);
        userRepository.save(user);
        log.info("Bootstrap admin '{}' created.", adminUsername);
    }
}
