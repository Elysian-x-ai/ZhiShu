package com.yizhaoqi.smartpai.service;

import com.yizhaoqi.smartpai.vector.VectorRecord;
import com.yizhaoqi.smartpai.vector.VectorSearchQuery;
import com.yizhaoqi.smartpai.vector.VectorSearchResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Validates a bounded ACL and citation sample before a vector-store cutover. */
@Service
public class VectorStoreMigrationAclValidator {
    private final VectorStoreRouter router;
    private final int sampleSize;

    public VectorStoreMigrationAclValidator(VectorStoreRouter router,
                                            @Value("${vector-store.migration.acl-sample-size:50}") int sampleSize) {
        this.router = router;
        this.sampleSize = Math.max(0, sampleSize);
    }

    public void validate(String targetProvider, List<VectorRecord> records) {
        if (records == null || records.isEmpty() || sampleSize == 0) {
            return;
        }
        sampleRecords(records).forEach(record -> validateRecord(targetProvider, record));
    }

    private List<VectorRecord> sampleRecords(List<VectorRecord> records) {
        Map<String, VectorRecord> representatives = new LinkedHashMap<>();
        for (VectorRecord record : records) {
            if (record.isPublic()) {
                representatives.putIfAbsent("public", record);
            }
            if (record.orgTag() != null && !record.orgTag().isBlank()) {
                representatives.putIfAbsent("organization", record);
            } else if (!record.isPublic()) {
                representatives.putIfAbsent("personal", record);
            }
            if (representatives.size() >= sampleSize) {
                break;
            }
        }
        List<VectorRecord> sample = new ArrayList<>(Math.min(sampleSize, records.size()));
        representatives.values().stream().limit(sampleSize).forEach(sample::add);
        if (sample.size() < sampleSize) {
            for (VectorRecord record : records) {
                if (sample.size() >= sampleSize) {
                    break;
                }
                if (!sample.contains(record)) {
                    sample.add(record);
                }
            }
        }
        return sample;
    }

    private void validateRecord(String targetProvider, VectorRecord record) {
        if (record.id() == null || record.fileMd5() == null || record.textContent() == null) {
            throw new IllegalStateException("迁移 ACL 校验失败：引用字段不完整");
        }
        List<Float> queryVector = toList(record.vector());
        VectorSearchQuery ownerQuery = new VectorSearchQuery(queryVector, "", 1,
                record.userId(), tags(record.orgTag()), false, VectorSearchQuery.SearchMode.SEMANTIC);
        VectorSearchResult ownerHit = findById(router.searchOnProviderStrict(targetProvider, ownerQuery), record.id());
        if (ownerHit == null || !sameCitation(record, ownerHit)) {
            throw new IllegalStateException("迁移 ACL 校验失败：所属用户无法检索到完整引用");
        }

        VectorSearchQuery anonymousQuery = new VectorSearchQuery(queryVector, "", 5,
                null, List.of(), true, VectorSearchQuery.SearchMode.SEMANTIC);
        List<VectorSearchResult> anonymousHits = router.searchOnProviderStrict(targetProvider, anonymousQuery);
        if (!record.isPublic() && findById(anonymousHits, record.id()) != null) {
            throw new IllegalStateException("迁移 ACL 校验失败：匿名检索泄露私有文档");
        }
        if (record.isPublic() && findById(anonymousHits, record.id()) == null) {
            throw new IllegalStateException("迁移 ACL 校验失败：公开文档无法被公开检索");
        }
    }

    private boolean sameCitation(VectorRecord record, VectorSearchResult hit) {
        return record.fileMd5().equals(hit.fileMd5())
                && record.chunkId() == hit.chunkId()
                && Objects.equals(record.textContent(), hit.textContent())
                && Objects.equals(record.userId(), hit.userId())
                && Objects.equals(record.orgTag(), hit.orgTag())
                && record.isPublic() == hit.isPublic()
                && Objects.equals(record.pageNumber(), hit.pageNumber())
                && Objects.equals(record.anchorText(), hit.anchorText());
    }

    private VectorSearchResult findById(List<VectorSearchResult> results, String id) {
        if (results == null) {
            return null;
        }
        return results.stream().filter(result -> result != null && id.equals(result.id())).findFirst().orElse(null);
    }

    private List<String> tags(String orgTag) {
        return orgTag == null || orgTag.isBlank() ? List.of() : List.of(orgTag);
    }

    private List<Float> toList(float[] vector) {
        ArrayList<Float> result = new ArrayList<>(vector.length);
        for (float value : vector) {
            result.add(value);
        }
        return result;
    }
}
