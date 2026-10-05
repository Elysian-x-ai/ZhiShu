package com.yizhaoqi.smartpai.controller;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yizhaoqi.smartpai.model.User;
import com.yizhaoqi.smartpai.repository.UserRepository;
import com.yizhaoqi.smartpai.service.VectorStoreConfigService;
import com.yizhaoqi.smartpai.service.VectorStoreMigrationService;
import com.yizhaoqi.smartpai.service.VectorStoreObservabilityService;
import com.yizhaoqi.smartpai.utils.JwtUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminVectorStoreAuditTest {
    private final UserRepository userRepository = mock(UserRepository.class);
    private final JwtUtils jwtUtils = mock(JwtUtils.class);
    private final VectorStoreConfigService configService = mock(VectorStoreConfigService.class);
    private final VectorStoreMigrationService migrationService = mock(VectorStoreMigrationService.class);
    private final VectorStoreObservabilityService observabilityService = mock(VectorStoreObservabilityService.class);
    private final Logger businessLogger = (Logger) LoggerFactory.getLogger("com.yizhaoqi.smartpai.business");
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private AdminController controller;

    @BeforeEach
    void setUp() {
        appender.start();
        businessLogger.addAppender(appender);
        controller = new AdminController();
        ReflectionTestUtils.setField(controller, "userRepository", userRepository);
        ReflectionTestUtils.setField(controller, "jwtUtils", jwtUtils);
        ReflectionTestUtils.setField(controller, "vectorStoreConfigService", configService);
        ReflectionTestUtils.setField(controller, "vectorStoreMigrationService", migrationService);
        ReflectionTestUtils.setField(controller, "vectorStoreObservabilityService", observabilityService);
        when(jwtUtils.extractUsernameFromToken("token")).thenReturn("admin");
        User admin = new User();
        admin.setUsername("admin");
        admin.setRole(User.Role.ADMIN);
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
    }

    @AfterEach
    void tearDown() {
        businessLogger.detachAppender(appender);
        appender.stop();
    }

    @Test
    void recordsAuditEventWhenVectorStoreConfigurationChanges() {
        VectorStoreConfigService.ProviderUpsertRequest provider =
                new VectorStoreConfigService.ProviderUpsertRequest(
                        "milvus", "http://localhost:19530", "default", "knowledge_base",
                        2048, "COSINE", null, true);
        VectorStoreConfigService.UpdateVectorStoreRequest request =
                new VectorStoreConfigService.UpdateVectorStoreRequest(List.of(provider));
        VectorStoreConfigService.SettingsView settings = VectorStoreConfigService.SettingsView.defaults();
        when(configService.updateSettings(request, "admin")).thenReturn(settings);

        var response = controller.updateVectorStores("Bearer token", request);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(appender.list.stream().anyMatch(event ->
                event.getFormattedMessage().contains("ADMIN_UPDATE_VECTOR_STORES")
                        && event.getFormattedMessage().contains("SUCCESS")));
    }
}
