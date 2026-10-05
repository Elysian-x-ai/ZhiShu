package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.client.EmbeddingClient;
import com.yizhaoqi.smartpai.entity.SearchResult;
import com.yizhaoqi.smartpai.model.User;
import com.yizhaoqi.smartpai.exception.CustomException;
import com.yizhaoqi.smartpai.repository.UserRepository;
import com.yizhaoqi.smartpai.repository.FileUploadRepository;
import com.yizhaoqi.smartpai.model.FileUpload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import com.yizhaoqi.smartpai.vector.VectorSearchQuery;
import com.yizhaoqi.smartpai.vector.VectorSearchResult;

import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 混合搜索服务，结合文本匹配和向量相似度搜索
 * 支持权限过滤，确保用户只能搜索其有权限访问的文档
 */
@Service
public class HybridSearchService {

    private static final Logger logger = LoggerFactory.getLogger(HybridSearchService.class);

    @Autowired
    private EmbeddingClient embeddingClient;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrgTagCacheService orgTagCacheService;

    @Autowired
    private FileUploadRepository fileUploadRepository;

    @Autowired
    private VectorStoreRouter vectorStoreRouter;

    @Autowired
    private VectorSearchFusionService vectorSearchFusionService;

    /**
     * 使用文本匹配和向量相似度进行混合搜索，支持权限过滤
     * 该方法确保用户只能搜索其有权限访问的文档（自己的文档、公开文档、所属组织的文档）
     *
     * @param query  查询字符串
     * @param userId 用户ID
     * @param topK   返回结果数量
     * @return 搜索结果列表
     */
    public List<SearchResult> searchWithPermission(String query, String userId, int topK) {
        // Keep user queries out of logs; operational diagnostics are exposed through
        // aggregate vector-store metrics instead.
        logger.debug("开始带权限搜索，用户ID: {}", userId);
        try {
            List<String> userEffectiveTags = getUserEffectiveOrgTags(userId);
            String userDbId = getUserDbId(userId);
            List<Float> queryVector = embedToVectorList(query, userId);
            if (queryVector == null) {
                return textOnlySearchWithPermission(query, userDbId, userEffectiveTags, topK);
            }
            VectorSearchQuery semanticQuery = new VectorSearchQuery(queryVector, query, topK, userDbId,
                    userEffectiveTags, true, VectorSearchQuery.SearchMode.SEMANTIC);
            VectorSearchQuery keywordQuery = new VectorSearchQuery(List.of(), query, topK, userDbId,
                    userEffectiveTags, true, VectorSearchQuery.SearchMode.KEYWORD);
            List<VectorSearchResult> semantic = vectorStoreRouter.searchOnProvider(
                    vectorStoreRouter.currentReadProvider(), semanticQuery);
            List<VectorSearchResult> keyword = vectorStoreRouter.searchOnProvider(VectorStoreConfigService.ES, keywordQuery);
            List<SearchResult> results = toSearchResults(vectorSearchFusionService.fuse(semantic, keyword, topK));
            attachFileNames(results);
            return results;
        } catch (Exception e) {
            logger.error("带权限的搜索失败", e);
            try {
                return textOnlySearchWithPermission(query, getUserDbId(userId), getUserEffectiveOrgTags(userId), topK);
            } catch (Exception fallbackError) {
                logger.error("后备搜索也失败", fallbackError);
                return Collections.emptyList();
            }
        }
    }

    private List<SearchResult> textOnlySearchWithPermission(String query, String userDbId,
                                                              List<String> userEffectiveTags, int topK) {
        try {
            VectorSearchQuery vectorQuery = new VectorSearchQuery(List.of(), query, topK, userDbId,
                    userEffectiveTags, true, VectorSearchQuery.SearchMode.KEYWORD);
            List<SearchResult> results = toSearchResults(vectorStoreRouter.searchOnProvider(
                    VectorStoreConfigService.ES, vectorQuery));
            attachFileNames(results);
            return results;
        } catch (Exception e) {
            logger.error("纯文本搜索失败", e);
            return new ArrayList<>();
        }
    }

    /** 原始搜索方法，保留向后兼容性并通过公开权限路径执行。 */
    public List<SearchResult> search(String query, int topK) {
        try {
            List<Float> queryVector = embedToVectorList(query, "system");
            if (queryVector == null) {
                return textOnlySearch(query, topK);
            }
            VectorSearchQuery semanticQuery = new VectorSearchQuery(queryVector, query, topK, "system",
                    List.of(), true, VectorSearchQuery.SearchMode.SEMANTIC);
            VectorSearchQuery keywordQuery = new VectorSearchQuery(List.of(), query, topK, "system",
                    List.of(), true, VectorSearchQuery.SearchMode.KEYWORD);
            List<VectorSearchResult> semantic = vectorStoreRouter.searchOnProvider(
                    vectorStoreRouter.currentReadProvider(), semanticQuery);
            List<VectorSearchResult> keyword = vectorStoreRouter.searchOnProvider(VectorStoreConfigService.ES, keywordQuery);
            List<SearchResult> results = toSearchResults(vectorSearchFusionService.fuse(semantic, keyword, topK));
            attachFileNames(results);
            return results;
        } catch (Exception e) {
            logger.error("搜索失败", e);
            try {
                return textOnlySearch(query, topK);
            } catch (Exception fallbackError) {
                throw new RuntimeException("搜索完全失败", fallbackError);
            }
        }
    }

    private List<SearchResult> textOnlySearch(String query, int topK) {
        VectorSearchQuery vectorQuery = new VectorSearchQuery(List.of(), query, topK, "system",
                List.of(), true, VectorSearchQuery.SearchMode.KEYWORD);
        List<SearchResult> results = toSearchResults(vectorStoreRouter.searchOnProvider(
                VectorStoreConfigService.ES, vectorQuery));
        attachFileNames(results);
        return results;
    }

    private List<SearchResult> toSearchResults(List<VectorSearchResult> results) {
        return results.stream().map(result -> new SearchResult(result.fileMd5(), result.chunkId(), result.textContent(),
                result.score(), result.userId(), result.orgTag(), result.isPublic(), null, result.pageNumber(),
                result.anchorText(), result.retrievalMode(), result.textContent())).toList();
    }

    /**
     * 生成查询向量，返回 List<Float>，失败时返回 null
     */
    private List<Float> embedToVectorList(String text, String requesterId) {
        try {
            List<float[]> vecs = embeddingClient.embed(List.of(text), requesterId, EmbeddingClient.UsageType.QUERY);
            if (vecs == null || vecs.isEmpty()) {
                logger.warn("生成的向量为空");
                return null;
            }
            float[] raw = vecs.get(0);
            List<Float> list = new ArrayList<>(raw.length);
            for (float v : raw) {
                list.add(v);
            }
            return list;
        } catch (Exception e) {
            logger.error("生成向量失败", e);
            return null;
        }
    }
    
    /**
     * 获取用户的有效组织标签（包含层级关系）
     */
    private List<String> getUserEffectiveOrgTags(String userId) {
        logger.debug("获取用户有效组织标签，用户ID: {}", userId);
        try {
            // 获取用户名
            User user;
            try {
                Long userIdLong = Long.parseLong(userId);
                logger.debug("解析用户ID为Long: {}", userIdLong);
                user = userRepository.findById(userIdLong)
                    .orElseThrow(() -> new CustomException("User not found with ID: " + userId, HttpStatus.NOT_FOUND));
                logger.debug("通过ID找到用户: {}", user.getUsername());
            } catch (NumberFormatException e) {
                // 如果userId不是数字格式，则假设它就是username
                logger.debug("用户ID不是数字格式，作为用户名查找: {}", userId);
                user = userRepository.findByUsername(userId)
                    .orElseThrow(() -> new CustomException("User not found: " + userId, HttpStatus.NOT_FOUND));
                logger.debug("通过用户名找到用户: {}", user.getUsername());
            }
            
            // 通过orgTagCacheService获取用户的有效标签集合
            List<String> effectiveTags = orgTagCacheService.getUserEffectiveOrgTags(user.getUsername());
            logger.debug("用户 {} 的有效组织标签: {}", user.getUsername(), effectiveTags);
            return effectiveTags;
        } catch (Exception e) {
            logger.error("获取用户有效组织标签失败: {}", e.getMessage(), e);
            return Collections.emptyList(); // 返回空列表作为默认值
        }
    }

    /**
     * 获取用户的数据库ID用于权限过滤
     */
    private String getUserDbId(String userId) {
        logger.debug("获取用户数据库ID，用户ID: {}", userId);
        try {
            // 获取用户名
            User user;
            try {
                Long userIdLong = Long.parseLong(userId);
                logger.debug("解析用户ID为Long: {}", userIdLong);
                user = userRepository.findById(userIdLong)
                    .orElseThrow(() -> new CustomException("User not found with ID: " + userId, HttpStatus.NOT_FOUND));
                logger.debug("通过ID找到用户: {}", user.getUsername());
                return userIdLong.toString(); // 如果输入已经是数字ID，直接返回
            } catch (NumberFormatException e) {
                // 如果userId不是数字格式，则假设它就是username
                logger.debug("用户ID不是数字格式，作为用户名查找: {}", userId);
                user = userRepository.findByUsername(userId)
                    .orElseThrow(() -> new CustomException("User not found: " + userId, HttpStatus.NOT_FOUND));
                logger.debug("通过用户名找到用户: {}, ID: {}", user.getUsername(), user.getId());
                return user.getId().toString(); // 返回用户的数据库ID
            }
        } catch (Exception e) {
            logger.error("获取用户数据库ID失败: {}", e.getMessage(), e);
            throw new RuntimeException("获取用户数据库ID失败", e);
        }
    }

    private void attachFileNames(List<SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return;
        }
        try {
            // 收集所有唯一的 fileMd5
            Set<String> md5Set = results.stream()
                    .map(SearchResult::getFileMd5)
                    .collect(Collectors.toSet());
            List<FileUpload> uploads = fileUploadRepository.findByFileMd5In(new java.util.ArrayList<>(md5Set));
            Map<String, String> md5ToName = uploads.stream()
                    .collect(Collectors.toMap(FileUpload::getFileMd5, FileUpload::getFileName, (existing, replacement) -> existing));
            // 填充文件名
            results.forEach(r -> r.setFileName(md5ToName.get(r.getFileMd5())));
        } catch (Exception e) {
            logger.error("补充文件名失败", e);
        }
    }
}
