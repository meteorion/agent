package com.example.servicedesk.ops;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 5.8 的验收：检查单全过（当前实现），且每项都真在测东西。
 */
class ReadinessCheckTest {

    @Test
    @DisplayName("六项自动检查全过")
    void allAutomatedChecksPass() throws Exception {
        List<ReadinessCheck.Item> items = ReadinessCheck.runAutomated();

        assertThat(items).hasSize(6);
        assertThat(items).allSatisfy(item -> assertThat(item.passed())
                .as("%s: %s", item.name(), item.detail()).isTrue());
    }

    @Test
    @DisplayName("门禁灵敏度那一项真的是在测「删 prompt 会红」")
    void sensitivityItemIsMeaningful() throws Exception {
        ReadinessCheck.Item sensitivity = ReadinessCheck.runAutomated().stream()
                .filter(i -> i.name().equals("门禁灵敏度")).findFirst().orElseThrow();

        assertThat(sensitivity.detail()).contains("变红");
    }

    @Test
    @DisplayName("人工清单不为空，且每条有责任人")
    void manualChecklistHasOwners() {
        assertThat(ReadinessCheck.manualChecklist()).isNotEmpty()
                .allSatisfy(m -> {
                    assertThat(m.item()).isNotBlank();
                    assertThat(m.owner()).isNotBlank();
                });
    }
}
