package com.opspilot;

import com.opspilot.support.TestInfrastructureConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import(TestInfrastructureConfiguration.class)
class OpsPilotApplicationTest {

    @Test
    void contextLoads() {
    }
}
