package com.example.servicedesk.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 3.2 的状态定义：**只放跨节点必须共享的东西**，并给强类型访问器。
 *
 * <p>为什么不在节点里传局部变量：节点之间唯一的通道就是 state。想共享什么，
 * 必须显式声明在 state 里——这是"真状态"的第一条纪律（也是 3.4 能断点续跑的前提）。
 */
public final class MemoryState extends AgentState {

    public MemoryState(Map<String, Object> initData) {
        super(initData);
    }

    /** 对话消息。**必须用追加合并**，否则每步都会把历史覆盖掉（§6 实验）。 */
    public List<String> messages() {
        return this.<List<String>>value("messages")
                .orElseGet(ArrayList::new);
    }

    /** 当前轮次：由节点显式 +1，不用"数消息条数"这种隐式规则。 */
    public int turn() {
        return this.<Integer>value("turn").orElse(0);
    }

    /** 最终答复（只有最后一个节点会写）。 */
    public String answer() {
        return this.value("answer", "");
    }
}
