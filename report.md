# BÁO CÁO KỸ THUẬT: STDIO POLLUTION & QUẢN LÝ TIẾN TRÌNH CON MCP TRÊN WINDOWS

**Dự án:** RikkeiExpress Multi-Server MCP Integration  
**Hệ điều hành:** Windows 11  
**Công nghệ:** Java 21, Spring Boot, Spring AI / Model Context Protocol (MCP) Java SDK  

---

## 1. Phân Tích Kỹ Thuật: Bẫy Stdio Pollution (Ô Nhiễm Luồng Chuẩn)

### 1.1. Bản chất cơ chế Stdio Transport trong MCP
Giao thức Model Context Protocol (MCP) sử dụng phương thức vận chuyển qua dòng lệnh tiêu chuẩn (`StdioClientTransport`) để kết nối giữa tiến trình cha (**Spring Boot MCP Client**) và các tiến trình con (**MCP Server** như Node.js/Python).

Mô hình luồng dữ liệu I/O:
- **Client $\rightarrow$ Server (`stdin` của Server / `stdout` của Client):** Truyền tải các khung tin JSON-RPC yêu cầu (Request/Notification).
- **Server $\rightarrow$ Client (`stdout` của Server / `stdin` của Client):** Truyền tải các khung tin JSON-RPC phản hồi (Response/Result).
- **Standard Error (`stderr`):** Kênh riêng biệt dành cho thông báo lỗi hoặc log phi cấu trúc.

```
+------------------------------------+             +--------------------------------------+
|     Spring Boot Client (Java)      |             |         Node.js MCP Server           |
|                                    |   stdout    |                                      |
|  [JSON-RPC Request Serializer]     | ----------> |  [stdin]  JSON-RPC Request Parser    |
|                                    |   stdin     |                                      |
|  [JSON-RPC Response Parser]        | <---------- |  [stdout] JSON-RPC Response Engine   |
|                                    |   stderr    |                                      |
|  [Stdio Log / Debug Listener]      | <---------- |  [stderr] Node / App Debug Logs      |
+------------------------------------+             +--------------------------------------+
```

### 1.2. Nguyên nhân bẫy "Stdio Pollution"
Theo mặc định của JVM và Spring Boot:
1. **Spring Boot Banner:** Khi khởi động, Spring Boot in biểu tượng ASCII banner trực tiếp ra `System.out` (`stdout`).
2. **Framework & Driver Logging:** Logback mặc định sử dụng `System.out` cho Console Appender; Hibernate xuất các câu lệnh SQL (`show-sql`), driver kết nối hoặc các thư viện bên thứ ba tự ý in `System.out.println()`.

Khi các dòng văn bản thuần (plain text) này bị đẩy vào luồng `stdout`, chúng xen lẫn vào dòng dữ liệu JSON-RPC. Bộ giải mã (Jackson / JSON-RPC Parser) của MCP SDK sẽ lập tức vấp phải ngoại lệ phân tích cú pháp (`JsonParseException` / `Malformed JSON-RPC Stream`), khiến Client không thể nhận dạng phản hồi, dẫn đến **treo tiến trình (hang)** hoặc **mất kết nối hoàn toàn**.

### 1.3. Giải pháp triệt tiêu Stdio Pollution
Để bảo vệ toàn vẹn luồng dữ liệu JSON-RPC, hai biện pháp bắt buộc được triển khai:
1. **Vô hiệu hóa Banner của Spring Boot** trong [`application.yml`](file:///f:/RikkeiEdu/IT213_AI_Intergration/Ss13/ex1/src/main/resources/application.yml):
   ```yaml
   spring:
     main:
       banner-mode: "off"
   ```
2. **Chuyển hướng toàn bộ Console Logging sang `System.err`** trong [`logback-spring.xml`](file:///f:/RikkeiEdu/IT213_AI_Intergration/Ss13/ex1/src/main/resources/logback-spring.xml):
   ```xml
   <appender name="STDERR_CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
       <target>System.err</target>
       <encoder>
           <pattern>%d{yyyy-MM-dd HH:mm:ss.SSS} [%thread] %-5level %logger{36} - %msg%n</pattern>
           <charset>UTF-8</charset>
       </encoder>
   </appender>
   ```
   *Kết quả:* Mọi thông điệp nhật ký của Spring Boot, Tomcat, Hibernate đều được đẩy qua kênh `stderr`, giữ cho `stdout` hoàn toàn sạch và chỉ phục vụ duy nhất các gói tin JSON-RPC.

---

## 2. Phân Tích Kịch Bản What-If & Quản Lý Tiến Trình Con (Subprocess Management)

### 2.1. Kịch bản khi MCP Server bị Crash hoặc Bị Treo (Hang/Timeout)
- **Khi MCP Server bị Crash (Đột ngột dừng tiến trình):**
  - Luồng `stdin`/`stdout` bị đóng từ phía OS.
  - Client nhận tín hiệu `EOF` và ném ra `McpTransportException` hoặc `IOException: Stream closed`.
  - **Khắc phục:** Bọc các tác vụ gọi MCP trong khối xử lý lỗi và cơ chế tái kết nối tự động (Circuit Breaker / Reconnect strategy).
- **Khi MCP Server bị Treo (Hang / Deadlock):**
  - Server không phản hồi dữ liệu về `stdout`. Nếu Client gọi đồng bộ (`McpSyncClient`) mà không có Timeout, Thread hiện tại của Spring Boot / Tomcat sẽ bị block vĩnh viễn $\rightarrow$ Cạn kiệt Thread Pool.
  - **Khắc phục:** Luôn ấn định thời gian timeout cho handshake và từng request:
    ```java
    McpClient.sync(transport)
        .requestTimeout(Duration.ofSeconds(15))
        .build();
    ```

### 2.2. Vấn đề tiến trình mồ côi (Orphaned Processes) trên Windows
Trên Windows, khi Java khởi tạo tiến trình thông qua `cmd.exe /c npx ...`, hệ điều hành tạo ra cây tiến trình phân cấp:
$$\text{JVM (Java)} \longrightarrow \text{cmd.exe (PID A)} \longrightarrow \text{npx.cmd (PID B)} \longrightarrow \text{node.exe (PID C)}$$

Khi ứng dụng Spring Boot bị tắt hoặc gọi phương thức `process.destroy()` thông thường, Windows chỉ hủy tiến trình cha trực tiếp (`cmd.exe`). Các tiến trình con cháu (`node.exe`) vẫn tiếp tục chạy ngầm trong hệ thống dưới dạng **Orphaned Process**, gây:
- Rò rỉ tài nguyên bộ nhớ (RAM).
- Chiếm dụng cổng mạng hoặc khóa (lock) tệp tin trong thư mục `C:/data/logistics/`.
- Tích tụ hàng chục tiến trình `node.exe` thừa thãi qua mỗi lần restart server.

### 2.3. Giải pháp dọn dẹp tiến trình mồ côi (Graceful Shutdown Hook)
Sử dụng Java 9+ ProcessHandle API trong Lifecycle Hook `@PreDestroy` của [`McpClientConfig.java`](file:///f:/RikkeiEdu/IT213_AI_Intergration/Ss13/ex1/src/main/java/com/example/ex1/config/McpClientConfig.java):

```java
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
```
Cơ chế này truy quét toàn bộ các tiến trình hậu duệ (`descendants`) do JVM sinh ra và gửi lệnh hủy trước khi JVM chấm dứt, đảm bảo không còn tiến trình `node.exe` nào bị bỏ rơi trên hệ điều hành.

---

## 3. Minh Chứng Chạy Thực Tế (Actual Console Logs)

Log console được trích xuất trực tiếp khi khởi động ứng dụng Spring Boot, chứng minh Client kết nối thành công tới cả hai MCP Server (`Postgres` và `FileSystem`):

```log
2026-08-27 19:35:14.233 [restartedMain] INFO  com.example.ex1.Ex1Application - Starting Ex1Application using Java 21.0.10 with PID 10752 (F:\RikkeiEdu\IT213_AI_Intergration\Ss13\ex1\build\classes\java\main started by ADMIN in F:\RikkeiEdu\IT213_AI_Intergration\Ss13\ex1)
2026-08-27 19:35:14.236 [restartedMain] INFO  com.example.ex1.Ex1Application - No active profile set, falling back to 1 default profile: "default"
2026-08-27 19:35:14.775 [restartedMain] INFO  o.s.boot.tomcat.TomcatWebServer - Tomcat initialized with port 8080 (http)
2026-08-27 19:35:14.810 [restartedMain] INFO  o.s.b.w.c.s.WebApplicationContextInitializer - Root WebApplicationContext: initialization completed in 544 ms

2026-08-27 19:35:14.847 [restartedMain] INFO  c.example.ex1.config.McpClientConfig - [MCP-CONFIG] Initializing Postgres MCP Client with DB: postgresql://localhost:5432/rikkei_logistics_db
2026-08-27 19:35:15.046 [restartedMain] INFO  c.example.ex1.config.McpClientConfig - [MCP-CONFIG] Sending Initialize handshake to Postgres MCP Server...
2026-08-27 19:35:16.021 [pool-2-thread-1] INFO  i.m.client.McpAsyncClient - Server response with Protocol: 2024-11-05, Capabilities: ServerCapabilities[experimental=null, logging=null, prompts=null, resources=ResourceCapabilities[subscribe=null, listChanged=null], tools=ToolCapabilities[listChanged=null]], Info: Implementation[name=example-servers/postgres, version=0.1.0] and Instructions null
2026-08-27 19:35:16.029 [restartedMain] INFO  c.example.ex1.config.McpClientConfig - [MCP-CONFIG] Postgres MCP Server initialized successfully! Server: example-servers/postgres v0.1.0

2026-08-27 19:35:16.031 [restartedMain] INFO  c.example.ex1.config.McpClientConfig - [MCP-CONFIG] Initializing FileSystem MCP Client with Path: C:/data/logistics
2026-08-27 19:35:16.032 [restartedMain] INFO  c.example.ex1.config.McpClientConfig - [MCP-CONFIG] Sending Initialize handshake to FileSystem MCP Server...
2026-08-27 19:35:17.046 [pool-11-thread-1] INFO  i.m.c.transport.StdioClientTransport - STDERR Message received: Secure MCP Filesystem Server running on stdio
2026-08-27 19:35:17.055 [pool-9-thread-1] INFO  i.m.client.McpAsyncClient - Server response with Protocol: 2024-11-05, Capabilities: ServerCapabilities[experimental=null, logging=null, prompts=null, resources=null, tools=ToolCapabilities[listChanged=true]], Info: Implementation[name=secure-filesystem-server, version=0.2.0] and Instructions null
2026-08-27 19:35:17.055 [restartedMain] INFO  c.example.ex1.config.McpClientConfig - [MCP-CONFIG] FileSystem MCP Server initialized successfully! Server: secure-filesystem-server v0.2.0
2026-08-27 19:35:17.057 [pool-11-thread-1] INFO  i.m.c.transport.StdioClientTransport - STDERR Message received: Client does not support MCP Roots, using allowed directories set from server args: [ 'C:\\data\\logistics' ]

2026-08-27 19:35:17.254 [restartedMain] INFO  com.example.ex1.Ex1Application - Started Ex1Application in 3.385 seconds (process running for 3.664)
2026-08-27 19:35:17.257 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner - ================================================================================
2026-08-27 19:35:17.257 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner -            RIKKEI EXPRESS - MULTI-SERVER MCP CLIENT STATUS REPORT               
2026-08-27 19:35:17.257 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner - ================================================================================
2026-08-27 19:35:17.257 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner - --> [POSTGRES MCP SERVER] Checking tools & capabilities...
2026-08-27 19:35:17.263 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner - --> [POSTGRES MCP SERVER] Successfully connected! Available tools count: 1
2026-08-27 19:35:17.264 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner -     * Postgres Tool: query - Run a read-only SQL query
2026-08-27 19:35:17.264 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner - --> [FILESYSTEM MCP SERVER] Checking tools & capabilities...
2026-08-27 19:35:17.278 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner - ================================================================================
2026-08-27 19:35:17.278 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner -            MCP CLIENTS INITIALIZATION AND VERIFICATION COMPLETE!                
2026-08-27 19:35:17.278 [restartedMain] INFO  c.example.ex1.runner.McpClientRunner - ================================================================================
```
