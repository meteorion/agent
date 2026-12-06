package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.CheckpointedGraph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.state.AgentState;

/**
 * 3.4 的命令行验证器：**用两个真实进程**证明断点续跑。
 *
 * <pre>
 *   java ... CheckpointCli start  t-1  target/cp  crash   # 在 act 之前硬退出（exit 3）
 *   java ... CheckpointCli resume t-1  target/cp           # 从检查点继续，直到 finish
 * </pre>
 */
public final class CheckpointCli {

    private CheckpointCli() {
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "start";
        String threadId = args.length > 1 ? args[1] : "t-1";
        Path dir = Path.of(args.length > 2 ? args[2] : "target/checkpoints");
        boolean crash = args.length > 3 && "crash".equals(args[3]);
        Files.createDirectories(dir);

        Runnable beforeAct = () -> {
            if (crash) {
                System.out.println("[进程] 即将 exit(3)：模拟 act 执行前进程被杀");
                System.out.flush();
                System.exit(3);
            }
        };

        CompiledGraph<AgentState> graph = CheckpointedGraph.build(dir, beforeAct);

        System.out.printf("[进程 %d] mode=%s thread=%s dir=%s%n",
                ProcessHandle.current().pid(), mode, threadId, dir.toAbsolutePath());
        AgentState state = "resume".equals(mode)
                ? CheckpointedGraph.resume(graph, threadId)
                : CheckpointedGraph.start(graph, threadId, Map.of("question", "重置 zhang.san 的 VPN 凭据"));

        System.out.println("step   : " + state.value("step", ""));
        System.out.println("answer : " + state.value("answer", ""));
        System.out.println("result : " + state.value("result", ""));
        System.out.println("检查点文件数: " + Files.list(dir).count());
    }
}
