package com.example.servicedesk.devtools;

import com.example.servicedesk.a2a.A2aClient;
import com.example.servicedesk.a2a.A2aServer;
import com.example.servicedesk.a2a.AgentCard;
import java.time.Duration;

/**
 * 4.2 的演示：客服 Agent 把"查资产"委派给资产 Agent（两个独立服务、两个端口）。
 */
public final class A2aDemo {

    private A2aDemo() {
    }

    public static void main(String[] args) throws Exception {
        // 资产 Agent：只会查台账（这里是确定性替身）
        try (A2aServer assetAgent = A2aServer.start(0, "资产台账 Agent", text ->
                text.contains("NB-2041")
                        ? "资产 NB-2041：归属 zhang.san，状态 在用"
                        : "台账未找到该资产")) {

            System.out.println("资产 Agent: " + assetAgent.baseUrl());
            A2aClient client = new A2aClient();

            System.out.println();
            System.out.println("=== ① 先看名片（不假设对方会什么）===");
            AgentCard card = client.fetchCard(assetAgent.baseUrl());
            System.out.println("name : " + card.name());
            System.out.println("url  : " + card.endpoint());
            System.out.println("skills: " + card.skills().stream().map(AgentCard.Skill::id).toList());
            System.out.println("示例: " + card.skills().get(0).examples());

            System.out.println();
            System.out.println("=== ② 委派任务（提交 → 轮询 → 产物）===");
            A2aClient.Delegation result = client.delegate(
                    assetAgent.baseUrl(), "查一下 NB-2041 是谁的", Duration.ofSeconds(3));
            System.out.println("taskId  : " + result.taskId());
            System.out.println("state   : " + result.state());
            System.out.println("artifact: " + result.artifact());
            System.out.println("completed: " + result.completed());

            System.out.println();
            System.out.println("=== ③ 任务不存在：404，而不是空结果 ===");
            try {
                new A2aClient().delegate("http://127.0.0.1:1", "x", Duration.ofMillis(300));
            } catch (RuntimeException e) {
                System.out.println("调用失败（预期）: " + e.getMessage().split("\n")[0]);
            }
        }
    }
}
