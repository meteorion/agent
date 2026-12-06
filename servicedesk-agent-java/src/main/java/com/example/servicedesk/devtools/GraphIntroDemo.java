package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.IfFlow;
import com.example.servicedesk.graph.TriageGraph;
import java.util.List;

/**
 * 3.1 的演示：同一批问题，if 版与图版给出同样的答复。
 *
 * <p>"结果一样"是本节的前提——**状态图不是为了改变行为，是为了让行为可读、可改、可中断**。
 */
public final class GraphIntroDemo {

    private GraphIntroDemo() {
    }

    public static void main(String[] args) {
        TriageGraph graph = new TriageGraph();
        IfFlow ifFlow = new IfFlow();

        List<String> questions = List.of(
                "VPN 密码忘了，重置步骤是什么",
                "zhang.san 有 vpn-reset 权限吗",
                "公司年会在哪办");

        System.out.printf("%-34s %-12s %-12s %s%n", "问题", "if 版路由", "图版路由", "一致");
        for (String question : questions) {
            IfFlow.Decision a = ifFlow.run(question);
            IfFlow.Decision b = graph.run(question);
            boolean same = a.route().equals(b.route()) && a.answer().equals(b.answer());
            System.out.printf("%-34s %-12s %-12s %s%n", question, a.route(), b.route(), same ? "✓" : "✗");
        }

        System.out.println();
        System.out.println("=== 图的形状（节点与边就是数据结构，不是画出来的）===");
        System.out.println("START → classify ─┬─(kb)────────▶ kb ─────────▶ END");
        System.out.println("                  ├─(permission)─▶ permission ─▶ END");
        System.out.println("                  └─(human)──────▶ human ──────▶ END");

        System.out.println();
        System.out.println("=== 加第四个分支时，两种写法的改动面 ===");
        System.out.println("if 版：在 run() 中间插一个 else if —— 要重读上下文，还有改坏上面分支的风险");
        System.out.println("图版：addNode(\"billing\") + addEdge + 映射表加一行 —— 三处新增，零处修改");
    }
}
