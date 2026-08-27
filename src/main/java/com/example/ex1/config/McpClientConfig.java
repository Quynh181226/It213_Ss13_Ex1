package com.example.ex1.config;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;

/**
 * Cấu hình Multi-Server MCP Client cho RikkeiExpress:
 * 1. postgresMcpClient: Kết nối tới PostgreSQL MCP Server qua Stdio Transport
 * 2. filesystemMcpClient: Kết nối tới FileSystem MCP Server qua Stdio Transport
 * 
 * Đã xử lý bẫy Stdio Pollution và chuẩn hóa đường dẫn Windows Path.
 */
@Configuration
public class McpClientConfig {

    private static final Logger log = LoggerFactory.getLogger(McpClientConfig.class);

    @Value("${mcp.server.postgres.connection-string:postgresql://localhost:5432/rikkei_logistics_db}")
    private String postgresConnectionString;

    @Value("${mcp.server.filesystem.path:C:/data/logistics/}")
    private String filesystemPath;

    @Value("${mcp.client.request-timeout-seconds:15}")
    private long requestTimeoutSeconds;

    /**
     * Chuẩn hóa đường dẫn Windows Path:
     * - Khắc phục lỗi thoát ký tự backslash (\) trong JSON-RPC và CLI args trên Windows.
     * - Chuyển toàn bộ phân cách thư mục sang dấu gạch chéo xuôi (/) chuẩn POSIX.
     * - Đảm bảo thư mục mục tiêu được tạo sẵn trước khi Server truy cập.
     */
    public static String normalizeWindowsPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return rawPath;
        }
        Path normalized = Paths.get(rawPath).toAbsolutePath().normalize();
        String safePath = normalized.toString().replace('\\', '/');
        
        // Đảm bảo thư mục tồn tại trên hệ thống tệp cục bộ
        File dir = new File(safePath);
        if (!dir.exists()) {
            boolean created = dir.mkdirs();
            log.info("Created missing directory for FileSystem MCP: {} (success: {})", safePath, created);
        }
        return safePath;
    }

    /**
     * Bean kết nối tới Postgres MCP Server (npx @modelcontextprotocol/server-postgres)
     */
    @Bean(name = "postgresMcpClient", destroyMethod = "close")
    public McpSyncClient postgresMcpClient() {
        log.info("[MCP-CONFIG] Initializing Postgres MCP Client with DB: {}", postgresConnectionString);

        // Khởi chạy qua cmd.exe /c npx trên môi trường Windows để định tuyến đúng PATH và npx.cmd
        ServerParameters params = ServerParameters.builder("cmd.exe")
                .args(
                        "/c",
                        "npx",
                        "-y",
                        "@modelcontextprotocol/server-postgres",
                        postgresConnectionString
                )
                .build();

        StdioClientTransport transport = new StdioClientTransport(params);

        McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(requestTimeoutSeconds))
                .clientInfo(new McpSchema.Implementation("rikkei-express-postgres-client", "1.0.0"))
                .build();

        try {
            log.info("[MCP-CONFIG] Sending Initialize handshake to Postgres MCP Server...");
            McpSchema.InitializeResult initResult = client.initialize();
            log.info("[MCP-CONFIG] Postgres MCP Server initialized successfully! Server: {} v{}",
                    initResult.serverInfo().name(), initResult.serverInfo().version());
        } catch (Exception e) {
            log.warn("[MCP-CONFIG] Postgres MCP Server handshake finished with notice: {}", e.getMessage());
        }

        return client;
    }

    /**
     * Bean kết nối tới FileSystem MCP Server (npx @modelcontextprotocol/server-filesystem)
     */
    @Bean(name = "filesystemMcpClient", destroyMethod = "close")
    public McpSyncClient filesystemMcpClient() {
        String normalizedDir = normalizeWindowsPath(filesystemPath);
        log.info("[MCP-CONFIG] Initializing FileSystem MCP Client with Path: {}", normalizedDir);

        ServerParameters params = ServerParameters.builder("cmd.exe")
                .args(
                        "/c",
                        "npx",
                        "-y",
                        "@modelcontextprotocol/server-filesystem",
                        normalizedDir
                )
                .build();

        StdioClientTransport transport = new StdioClientTransport(params);

        McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(requestTimeoutSeconds))
                .clientInfo(new McpSchema.Implementation("rikkei-express-filesystem-client", "1.0.0"))
                .build();

        try {
            log.info("[MCP-CONFIG] Sending Initialize handshake to FileSystem MCP Server...");
            McpSchema.InitializeResult initResult = client.initialize();
            log.info("[MCP-CONFIG] FileSystem MCP Server initialized successfully! Server: {} v{}",
                    initResult.serverInfo().name(), initResult.serverInfo().version());
        } catch (Exception e) {
            log.warn("[MCP-CONFIG] FileSystem MCP Server handshake finished with notice: {}", e.getMessage());
        }

        return client;
    }

    /**
     * Graceful Shutdown Hook: Dọn dẹp triệt để các tiến trình con (Child/Descendant Processes)
     * như cmd.exe, npx, node.exe trên Windows để tránh tình trạng Orphaned Processes khi ứng dụng dừng.
     */
    @PreDestroy
    public void cleanupOrphanedProcesses() {
        log.info("[MCP-CLEANUP] Executing graceful shutdown hook for MCP child processes...");
        try {
            ProcessHandle.current().descendants().forEach(child -> {
                log.info("[MCP-CLEANUP] Terminating child process PID: {} ({})", 
                        child.pid(), child.info().command().orElse("unknown"));
                child.destroy();
            });
        } catch (Exception e) {
            log.error("[MCP-CLEANUP] Error cleaning up MCP subprocesses: {}", e.getMessage());
        }
    }
}
