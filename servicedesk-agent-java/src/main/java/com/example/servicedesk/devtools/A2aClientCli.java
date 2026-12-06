package com.example.servicedesk.devtools;

import com.example.servicedesk.a2a.A2aClient;
import com.example.servicedesk.a2a.AgentCard;
import java.time.Duration;

/**
 * 4.2 的两进程验证器（客户端）：看名片 → 委派 → 打印结果。
 *
 * <pre>java ... A2aClientCli http://127.0.0.1:47831</pre>
 */
public final class A2aClientCli {

    private A2aClientCli() {
    }

    public static void main(String[] args) {
        String baseUrl = args.length > 0 ? args[0] : "http://127.0.0.1:47831";
        A2aClient client = new A2aClient();

        AgentCard card = client.fetchCard(baseUrl);
        System.out.printf("[客户端 pid=%d] 名片: %s，skills=%s%n",
                ProcessHandle.current().pid(), card.name(),
                card.skills().stream().map(AgentCard.Skill::id).toList());

        A2aClient.Delegation result = client.delegate(baseUrl,
                "查一下 NB-2041 是谁的", Duration.ofSeconds(5));
        System.out.println("taskId  : " + result.taskId());
        System.out.println("state   : " + result.state());
        System.out.println("artifact: " + result.artifact());
    }
}
