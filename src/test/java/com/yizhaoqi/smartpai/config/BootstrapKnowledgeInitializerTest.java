package com.yizhaoqi.smartpai.config;

import com.yizhaoqi.smartpai.model.FileUpload;
import com.yizhaoqi.smartpai.model.User;
import com.yizhaoqi.smartpai.repository.DocumentVectorRepository;
import com.yizhaoqi.smartpai.repository.FileUploadRepository;
import com.yizhaoqi.smartpai.repository.UserRepository;
import com.yizhaoqi.smartpai.service.ElasticsearchService;
import com.yizhaoqi.smartpai.service.ParseService;
import com.yizhaoqi.smartpai.service.VectorizationService;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BootstrapKnowledgeInitializerTest {

    @Mock
    private ParseService parseService;

    @Mock
    private VectorizationService vectorizationService;

    @Mock
    private ElasticsearchService elasticsearchService;

    @Mock
    private FileUploadRepository fileUploadRepository;

    @Mock
    private DocumentVectorRepository documentVectorRepository;

    @Mock
    private MinioClient minioClient;

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private BootstrapKnowledgeInitializer initializer;

    @TempDir
    Path tempDir;

    @Test
    void shouldSkipWhenBootstrapDocumentAlreadyReady() throws Exception {
        Path pdfPath = createPdfLikeFile("zhishu.md", "zhishu ready");
        String fileMd5 = md5For(pdfPath);

        FileUpload existingFile = new FileUpload();
        existingFile.setFileMd5(fileMd5);
        existingFile.setFileName("zhishu.md");
        existingFile.setOrgTag("default");
        existingFile.setPublic(true);
        existingFile.setStatus(1);
        existingFile.setUserId("1");

        configureInitializer(pdfPath);
        mockAdminUser(1L, "admin");
        when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "zhishu.md"))
                .thenReturn(Collections.emptyList());
        when(fileUploadRepository.findFirstByFileMd5AndUserIdOrderByCreatedAtDesc(fileMd5, "1"))
                .thenReturn(Optional.of(existingFile));
        when(fileUploadRepository.countByFileMd5AndUserId(fileMd5, "1")).thenReturn(1L);
        when(documentVectorRepository.countByFileMd5(fileMd5)).thenReturn(2L);
        when(documentVectorRepository.countByFileMd5AndPageNumberIsNotNull(fileMd5)).thenReturn(2L);
        when(elasticsearchService.countByFileMd5(fileMd5)).thenReturn(2L);

        initializer.run();

        verify(parseService, never()).parseAndSave(anyString(), any(), anyString(), anyString(), anyBoolean());
        verify(vectorizationService, never()).vectorize(anyString(), anyString(), anyString(), anyBoolean(), anyString());
        verify(fileUploadRepository, never()).save(any(FileUpload.class));
        verify(minioClient, never()).putObject(any(PutObjectArgs.class));
    }

    @Test
    void shouldImportWhenBootstrapDocumentMissing() throws Exception {
        Path pdfPath = createPdfLikeFile("zhishu.md", "zhishu import");
        String fileMd5 = md5For(pdfPath);

        configureInitializer(pdfPath);
        mockAdminUser(1L, "admin");
        when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "zhishu.md"))
                .thenReturn(Collections.emptyList());
        when(fileUploadRepository.findFirstByFileMd5AndUserIdOrderByCreatedAtDesc(fileMd5, "1"))
                .thenReturn(Optional.empty());
        when(fileUploadRepository.countByFileMd5AndUserId(fileMd5, "1")).thenReturn(0L);
        when(documentVectorRepository.countByFileMd5(fileMd5)).thenReturn(0L);
        when(documentVectorRepository.countByFileMd5AndPageNumberIsNotNull(fileMd5)).thenReturn(0L);
        when(elasticsearchService.countByFileMd5(fileMd5)).thenReturn(0L);
        doNothing().when(vectorizationService).vectorize(fileMd5, "1", "default", true, "system-bootstrap");
        when(minioClient.putObject(any(PutObjectArgs.class))).thenReturn(null);

        initializer.run();

        ArgumentCaptor<PutObjectArgs> putObjectCaptor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minioClient).putObject(putObjectCaptor.capture());
        assertEquals("text/markdown", putObjectCaptor.getValue().contentType());
        verify(parseService).parseAndSave(anyString(), any(), anyString(), anyString(), anyBoolean());
        verify(vectorizationService).vectorize(fileMd5, "1", "default", true, "system-bootstrap");

        ArgumentCaptor<FileUpload> captor = ArgumentCaptor.forClass(FileUpload.class);
        verify(fileUploadRepository).save(captor.capture());

        FileUpload savedFile = captor.getValue();
        assertEquals(fileMd5, savedFile.getFileMd5());
        assertEquals("zhishu.md", savedFile.getFileName());
        assertEquals("1", savedFile.getUserId());
        assertEquals("default", savedFile.getOrgTag());
        assertTrue(savedFile.isPublic());
    }

    @Test
    void shouldDeleteDuplicateBootstrapRecordsBeforeSkippingImport() throws Exception {
        Path pdfPath = createPdfLikeFile("zhishu.md", "zhishu duplicate");
        String fileMd5 = md5For(pdfPath);

        FileUpload newest = new FileUpload();
        newest.setId(1L);
        newest.setFileMd5(fileMd5);
        newest.setFileName("zhishu.md");
        newest.setOrgTag("default");
        newest.setPublic(true);
        newest.setStatus(1);
        newest.setUserId("1");

        FileUpload duplicate = new FileUpload();
        duplicate.setId(2L);
        duplicate.setFileMd5(fileMd5);
        duplicate.setFileName("zhishu.md");
        duplicate.setOrgTag("default");
        duplicate.setPublic(true);
        duplicate.setStatus(1);
        duplicate.setUserId("1");

        configureInitializer(pdfPath);
        mockAdminUser(1L, "admin");
        when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "zhishu.md"))
                .thenReturn(List.of(newest, duplicate));
        when(fileUploadRepository.findFirstByFileMd5AndUserIdOrderByCreatedAtDesc(fileMd5, "1"))
                .thenReturn(Optional.of(newest));
        when(fileUploadRepository.countByFileMd5AndUserId(fileMd5, "1")).thenReturn(1L);
        when(documentVectorRepository.countByFileMd5(fileMd5)).thenReturn(2L);
        when(documentVectorRepository.countByFileMd5AndPageNumberIsNotNull(fileMd5)).thenReturn(2L);
        when(elasticsearchService.countByFileMd5(fileMd5)).thenReturn(2L);

        initializer.run();

        verify(fileUploadRepository).deleteAll(List.of(duplicate));
        verify(parseService, never()).parseAndSave(anyString(), any(), anyString(), anyString(), anyBoolean());
        verify(vectorizationService, never()).vectorize(anyString(), anyString(), anyString(), anyBoolean(), anyString());
    }

    @Test
    void shouldPreserveDifferentMd5FileWithCurrentBootstrapName() throws Exception {
        Path documentPath = createPdfLikeFile("zhishu.md", "zhishu current content");
        String currentFileMd5 = md5For(documentPath);

        FileUpload userUpload = new FileUpload();
        userUpload.setFileMd5("user-upload-with-zhishu-name");
        userUpload.setFileName("zhishu.md");
        userUpload.setOrgTag("default");
        userUpload.setPublic(true);
        userUpload.setStatus(1);
        userUpload.setUserId("1");

        configureInitializer(documentPath);
        mockAdminUser(1L, "admin");
        when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "zhishu.md"))
                .thenReturn(List.of(userUpload));
        when(fileUploadRepository.findFirstByFileMd5AndUserIdOrderByCreatedAtDesc(currentFileMd5, "1"))
                .thenReturn(Optional.empty());
        when(minioClient.putObject(any(PutObjectArgs.class))).thenReturn(null);

        initializer.run();

        verify(elasticsearchService, never()).deleteByFileMd5AndUserId("user-upload-with-zhishu-name", "1");
        verify(documentVectorRepository, never()).deleteByFileMd5AndUserId("user-upload-with-zhishu-name", "1");
        verify(fileUploadRepository, never()).deleteByFileMd5AndUserId("user-upload-with-zhishu-name", "1");
    }

    @Test
    void shouldRemoveLegacyBootstrapDocumentBeforeImportingZhishu() throws Exception {
        Path documentPath = createPdfLikeFile("zhishu.md", "zhishu migration");
        String currentFileMd5 = md5For(documentPath);
        String legacyFileMd5 = "3b97a00df5f5be7a56785fbedaad1e4b";

        FileUpload legacyBootstrap = new FileUpload();
        legacyBootstrap.setFileMd5(legacyFileMd5);
        legacyBootstrap.setFileName("paismart.pdf");
        legacyBootstrap.setOrgTag("default");
        legacyBootstrap.setPublic(true);
        legacyBootstrap.setStatus(1);
        legacyBootstrap.setUserId("1");

        configureInitializer(documentPath);
        mockAdminUser(1L, "admin");
        when(fileUploadRepository.findByFileNameOrderByCreatedAtDesc("paismart.pdf"))
                .thenReturn(List.of(legacyBootstrap));
        when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "zhishu.md"))
                .thenReturn(Collections.emptyList());
        when(fileUploadRepository.findFirstByFileMd5AndUserIdOrderByCreatedAtDesc(currentFileMd5, "1"))
                .thenReturn(Optional.empty());
        when(minioClient.putObject(any(PutObjectArgs.class))).thenReturn(null);

        initializer.run();

        verify(elasticsearchService).deleteByFileMd5AndUserId(legacyFileMd5, "1");
        verify(documentVectorRepository).deleteByFileMd5AndUserId(legacyFileMd5, "1");
        verify(fileUploadRepository).deleteByFileMd5AndUserId(legacyFileMd5, "1");
        verify(parseService).parseAndSave(eq(currentFileMd5), any(), anyString(), anyString(), anyBoolean());
        verify(vectorizationService).vectorize(currentFileMd5, "1", "default", true, "system-bootstrap");
    }

    @Test
    void shouldRemoveLegacyBootstrapOwnedByAnotherAdministrator() throws Exception {
        Path documentPath = createPdfLikeFile("zhishu.md", "zhishu migration from previous admin");
        String currentFileMd5 = md5For(documentPath);
        String legacyFileMd5 = "3b97a00df5f5be7a56785fbedaad1e4b";

        FileUpload legacyBootstrap = new FileUpload();
        legacyBootstrap.setFileMd5(legacyFileMd5);
        legacyBootstrap.setFileName("paismart.pdf");
        legacyBootstrap.setOrgTag("default");
        legacyBootstrap.setPublic(true);
        legacyBootstrap.setStatus(1);
        legacyBootstrap.setUserId("2");

        User oldAdmin = new User();
        oldAdmin.setId(2L);
        oldAdmin.setUsername("old-admin");
        oldAdmin.setRole(User.Role.ADMIN);

        configureInitializer(documentPath);
        mockAdminUser(1L, "admin");
        when(userRepository.findAll()).thenReturn(List.of(oldAdmin));
        when(fileUploadRepository.findByFileNameOrderByCreatedAtDesc("paismart.pdf"))
                .thenReturn(List.of(legacyBootstrap));
        when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "zhishu.md"))
                .thenReturn(Collections.emptyList());
        when(fileUploadRepository.findFirstByFileMd5AndUserIdOrderByCreatedAtDesc(currentFileMd5, "1"))
                .thenReturn(Optional.empty());
        when(minioClient.putObject(any(PutObjectArgs.class))).thenReturn(null);

        initializer.run();

        verify(elasticsearchService).deleteByFileMd5AndUserId(legacyFileMd5, "2");
        verify(documentVectorRepository).deleteByFileMd5AndUserId(legacyFileMd5, "2");
        verify(fileUploadRepository).deleteByFileMd5AndUserId(legacyFileMd5, "2");
    }

    @Test
    void shouldPreserveUserUploadedDocumentWithLegacyFileName() throws Exception {
        Path documentPath = createPdfLikeFile("zhishu.md", "zhishu preserve user file");
        String currentFileMd5 = md5For(documentPath);
        String userFileMd5 = "user-upload-with-legacy-name";

        FileUpload userUpload = new FileUpload();
        userUpload.setFileMd5(userFileMd5);
        userUpload.setFileName("paismart.pdf");
        userUpload.setOrgTag("default");
        userUpload.setPublic(true);
        userUpload.setStatus(1);
        userUpload.setUserId("1");

        configureInitializer(documentPath);
        mockAdminUser(1L, "admin");
        when(fileUploadRepository.findByFileNameOrderByCreatedAtDesc("paismart.pdf"))
                .thenReturn(List.of(userUpload));
        when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "zhishu.md"))
                .thenReturn(Collections.emptyList());
        when(fileUploadRepository.findFirstByFileMd5AndUserIdOrderByCreatedAtDesc(currentFileMd5, "1"))
                .thenReturn(Optional.empty());
        when(minioClient.putObject(any(PutObjectArgs.class))).thenReturn(null);

        initializer.run();

        verify(elasticsearchService, never()).deleteByFileMd5AndUserId(userFileMd5, "1");
        verify(documentVectorRepository, never()).deleteByFileMd5AndUserId(userFileMd5, "1");
        verify(fileUploadRepository, never()).deleteByFileMd5AndUserId(userFileMd5, "1");
    }

    @Test
    void shouldPreserveSharedObjectWhenAnotherUserReferencesLegacyBootstrapContent() throws Exception {
        Path documentPath = createPdfLikeFile("zhishu.md", "zhishu shared content");
        String currentFileMd5 = md5For(documentPath);
        String legacyFileMd5 = "3b97a00df5f5be7a56785fbedaad1e4b";

        FileUpload legacyBootstrap = new FileUpload();
        legacyBootstrap.setFileMd5(legacyFileMd5);
        legacyBootstrap.setFileName("paismart.pdf");
        legacyBootstrap.setOrgTag("default");
        legacyBootstrap.setPublic(true);
        legacyBootstrap.setStatus(1);
        legacyBootstrap.setUserId("1");

        configureInitializer(documentPath);
        mockAdminUser(1L, "admin");
        when(fileUploadRepository.findByFileNameOrderByCreatedAtDesc("paismart.pdf"))
                .thenReturn(List.of(legacyBootstrap));
        when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "zhishu.md"))
                .thenReturn(Collections.emptyList());
        when(fileUploadRepository.findFirstByFileMd5AndUserIdOrderByCreatedAtDesc(currentFileMd5, "1"))
                .thenReturn(Optional.empty());
        when(fileUploadRepository.countByFileMd5(legacyFileMd5)).thenReturn(1L);
        when(minioClient.putObject(any(PutObjectArgs.class))).thenReturn(null);

        initializer.run();

        verify(elasticsearchService).deleteByFileMd5AndUserId(legacyFileMd5, "1");
        verify(documentVectorRepository).deleteByFileMd5AndUserId(legacyFileMd5, "1");
        verify(fileUploadRepository).deleteByFileMd5AndUserId(legacyFileMd5, "1");
        verify(minioClient, never()).removeObject(argThat(args ->
                ("merged/" + legacyFileMd5).equals(args.object())));
    }

    private void configureInitializer(Path pdfPath) {
        ReflectionTestUtils.setField(initializer, "bootstrapDocumentPath", pdfPath.toString());
        ReflectionTestUtils.setField(initializer, "bootstrapOrgTag", "default");
        ReflectionTestUtils.setField(initializer, "bootstrapPublic", true);
        ReflectionTestUtils.setField(initializer, "bootstrapUserId", "system-bootstrap");
        ReflectionTestUtils.setField(initializer, "minioBucketName", "uploads");
        ReflectionTestUtils.setField(initializer, "adminUsername", "admin");
        lenient().when(fileUploadRepository.findByUserIdAndFileNameOrderByCreatedAtDesc("1", "paismart.pdf"))
                .thenReturn(Collections.emptyList());
        lenient().when(fileUploadRepository.findByFileNameOrderByCreatedAtDesc("paismart.pdf"))
                .thenReturn(Collections.emptyList());
    }

    private Path createPdfLikeFile(String fileName, String content) throws IOException {
        Path path = tempDir.resolve(fileName);
        Files.writeString(path, content);
        return path;
    }

    private String md5For(Path path) {
        return (String) ReflectionTestUtils.invokeMethod(initializer, "calculateMd5", path);
    }

    private void mockAdminUser(Long id, String username) {
        User adminUser = new User();
        adminUser.setId(id);
        adminUser.setUsername(username);
        adminUser.setRole(User.Role.ADMIN);
        when(userRepository.findByUsername(username)).thenReturn(Optional.of(adminUser));
    }
}
