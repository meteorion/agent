package com.example.servicedesk.graph;

/**
 * 3.1 的对照组：用一长串 if-else 写同一个分诊流程。
 *
 * <p>它现在看起来还行——**三个分支、四十行**。问题不在今天，在第三次改动：
 * 加一个"计费争议"分支时，你要在方法中间插一段，还要小心别改坏上面两个分支的次序。
 */
public final class IfFlow {

    /** 路由结果：走哪条路 + 给出的答复。 */
    public record Decision(String route, String answer) {
    }

    public Decision run(String question) {
        String q = question == null ? "" : question.toLowerCase();

        if (q.contains("怎么") || q.contains("步骤") || q.contains("流程")) {
            return new Decision("kb", "知识库答复：重置 VPN 密码分三步，第一步登录门户…");
        } else if (q.contains("权限") || q.contains("角色")) {
            return new Decision("permission", "权限答复：zhang.san 拥有 vpn-reset，可直接执行。");
        } else {
            return new Decision("human", "转人工：该问题不在知识库与权限系统的覆盖范围内。");
        }
    }
}
