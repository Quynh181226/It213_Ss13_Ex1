package com.example.ex1.runner;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Component
public class McpClientRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(McpClientRunner.class);

    private final McpSyncClient postgresMcpClient;
    private final McpSyncClient filesystemMcpClient;

    public McpClientRunner(
            @Qualifier("postgresMcpClient") McpSyncClient postgresMcpClient,
            @Qualifier("filesystemMcpClient") McpSyncClient filesystemMcpClient
    ) {
        this.postgresMcpClient = postgresMcpClient;
        this.filesystemMcpClient = filesystemMcpClient;
    }

    @Override
    public void run(String... args) {
        log.info("================================================================================");
        log.info("           RIKKEI EXPRESS - MULTI-SERVER MCP CLIENT STATUS REPORT               ");
        log.info("================================================================================");

        // 1. Kiểm tra kết nối Postgres MCP Server
        try {
            log.info("--> [POSTGRES MCP SERVER] Checking tools & capabilities...");
            McpSchema.ListToolsResult pgTools = postgresMcpClient.listTools();
            log.info("--> [POSTGRES MCP SERVER] Successfully connected! Available tools count: {}", 
                    pgTools.tools() != null ? pgTools.tools().size() : 0);
            if (pgTools.tools() != null) {
                pgTools.tools().forEach(tool -> log.info("    * Postgres Tool: {} - {}", tool.name(), tool.description()));
            }
        } catch (Exception e) {
            log.warn("--> [POSTGRES MCP SERVER] Notice: {}", e.getMessage());
        }

        // 2. Kiểm tra kết nối FileSystem MCP Server
        try {
            log.info("--> [FILESYSTEM MCP SERVER] Checking tools & capabilities...");
            McpSchema.ListToolsResult fsTools = filesystemMcpClient.listTools();
            log.info("--> [FILESYSTEM MCP SERVER] Successfully connected! Available tools count: {}", 
                    fsTools.tools() != null ? fsTools.tools().size() : 0);
            if (fsTools.tools() != null) {
                fsTools.tools().forEach(tool -> log.info("    * FileSystem Tool: {} - {}", tool.name(), tool.description()));
            }
        } catch (Exception e) {
            log.warn("--> [FILESYSTEM MCP SERVER] Notice: {}", e.getMessage());
        }

        log.info("================================================================================");
        log.info("           MCP CLIENTS INITIALIZATION AND VERIFICATION COMPLETE!                ");
        log.info("================================================================================");
    }
}
