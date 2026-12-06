package com.example.servicedesk.devtools;

import com.example.servicedesk.memory.ShortTermMemory;
import java.util.List;

/**
 * 4.4 的演示：30 轮对话，第 1 轮提到工单号 SD-123，看三种策略还记不记得。
 */
public final class MemoryDemo {

    private MemoryDemo() {
    }

    public static void main(String[] args) {
        for (ShortTermMemory.Strategy strategy : ShortTermMemory.Strategy.values()) {
            ShortTermMemory memory = new ShortTermMemory(600, strategy, 4);
            seed(memory);

            ShortTermMemory.Rendered rendered = memory.render();
            System.out.printf("%n=== %s ===%n", memory.describe());
            System.out.printf("轮数=%d，渲染 token=%d，保住事实=%s%n",
                    memory.turnCount(), rendered.tokens(), rendered.keptFact());
            System.out.println("渲染结果（节选）：");
            String text = rendered.text().replace("\n", " ⏎ ");
            System.out.println("  " + (text.length() <= 160 ? text : text.substring(0, 160) + "…"));
        }

        System.out.println();
        System.out.println("=== 结论 ===");
        System.out.println("滑窗 : 只留最近 4 轮 → 第 1 轮的 SD-123 丢了");
        System.out.println("摘要 : 旧轮次截断成 20 字 → 事实在句尾时仍然丢（摘要≠保真）");
        System.out.println("分层 : 摘要 + 独立事实表 → SD-123 原样保留");
    }

    /** 第 1 轮埋事实（且放在句尾，专门用来暴露"截断式摘要"的丢失）。 */
    private static void seed(ShortTermMemory memory) {
        memory.add("user", "你好，我是 A 区 3 楼研发部的同事，麻烦看下我的工单号是 SD-123，网络一直断");
        List<String> chatter = List.of(
                "好的，我先看下工单状态",
                "请问是哪个办公区",
                "A 区 3 楼",
                "收到，我查一下交换机",
                "最近有做过网络调整吗",
                "没有，从昨天开始就不稳定",
                "明白，我这边看到一些丢包",
                "大概什么时候能好",
                "我先升级到网络组",
                "需要我做什么吗",
                "暂时不用，保持在线即可",
                "好的",
                "有进展了吗",
                "正在处理，请稍等",
                "大概还要多久",
                "预计半小时",
                "好的谢谢",
                "不客气",
                "还有个问题，VPN 也连不上",
                "VPN 的问题我另开工单",
                "好的",
                "工单号是多少",
                "我稍后发你",
                "好的",
                "现在网络恢复了吗",
                "还在处理中",
                "好的",
                "麻烦快一点",
                "收到");
        for (int i = 0; i < chatter.size(); i++) {
            memory.add(i % 2 == 0 ? "user" : "assistant", chatter.get(i));
        }
    }
}
