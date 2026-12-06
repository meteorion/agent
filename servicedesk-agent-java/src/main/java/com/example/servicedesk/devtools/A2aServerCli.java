package com.example.servicedesk.devtools;

import com.example.servicedesk.a2a.A2aServer;

/**
 * 4.2 的两进程验证器（服务端）：启动后一直运行，等待委派。
 *
 * <pre>java ... A2aServerCli 47831</pre>
 */
public final class A2aServerCli {

    private A2aServerCli() {
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 47831;
        A2aServer server = A2aServer.start(port, "资产台账 Agent", text ->
                text.contains("NB-2041") ? "资产 NB-2041：归属 zhang.san" : "台账未找到该资产");

        System.out.println("A2A Server 就绪: " + server.baseUrl() + " (pid=" + ProcessHandle.current().pid() + ")");
        System.out.flush();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        Thread.currentThread().join();   // 一直服务，直到进程被结束
    }
}
