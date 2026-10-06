<script setup lang="tsx">
import { computed, onMounted, ref } from 'vue';
import { NAlert, NButton, NEmpty, NInput, NInputNumber, NSelect, NSpace, NSpin, NSwitch, NTag } from 'naive-ui';
import PageFrame from '@/components/common/page-frame.vue';

type ProviderKey = 'es' | 'milvus';

const loading = ref(false);
const saving = ref(false);
const testing = ref<ProviderKey | null>(null);
const migrating = ref(false);
const switching = ref(false);
const settings = ref<Api.Admin.VectorStoreSettings | null>(null);
const migration = ref<Api.Admin.VectorStoreMigration | null>(null);

const providerOrder: ProviderKey[] = ['es', 'milvus'];

const providers = computed(() => {
  if (!settings.value) return [];
  return providerOrder
    .map(provider => settings.value?.providers[provider])
    .filter(Boolean) as Api.Admin.VectorStoreProvider[];
});

const milvus = computed(() => settings.value?.providers.milvus);
const runtime = computed(() => settings.value?.runtime);
const migrationReady = computed(() => runtime.value?.migrationStatus === 'SUCCEEDED');
const milvusEnabled = computed(() => Boolean(milvus.value?.enabled));
const milvusActive = computed(() => Boolean(milvus.value?.active));

function cloneProvider(item: Api.Admin.VectorStoreProvider): Api.Admin.VectorStoreProvider {
  return {
    ...item,
    databaseName: item.databaseName ?? null,
    collectionName: item.collectionName ?? null,
    dimension: Number(item.dimension || 2048),
    metricType: item.metricType || 'COSINE',
    enabled: Boolean(item.enabled),
    active: Boolean(item.active),
    credentialMasked: item.credentialMasked || '',
    credentialInput: ''
  };
}

function cloneSettings(payload: Api.Admin.VectorStoreSettings): Api.Admin.VectorStoreSettings {
  return {
    providers: Object.fromEntries(
      Object.entries(payload.providers || {}).map(([key, value]) => [key, cloneProvider(value)])
    ),
    runtime: { ...payload.runtime }
  };
}

async function loadSettings() {
  loading.value = true;
  const { error, data } = await request<Api.Admin.VectorStoreSettings>({ url: '/admin/vector-stores' });
  if (!error && data) settings.value = cloneSettings(data);
  loading.value = false;
}

function providerPayload(item: Api.Admin.VectorStoreProvider) {
  return {
    provider: item.provider,
    endpoint: item.endpoint,
    databaseName: item.databaseName,
    collectionName: item.collectionName,
    dimension: item.dimension,
    metricType: item.metricType,
    modelVersion: item.modelVersion,
    enabled: item.enabled,
    apiKey: item.credentialInput?.trim() || ''
  };
}

async function saveSettings(): Promise<boolean> {
  if (!settings.value) return false;
  saving.value = true;
  try {
    const { error, data } = await request<Api.Admin.VectorStoreSettings>({
      url: '/admin/vector-stores',
      method: 'put',
      data: { providers: providers.value.map(providerPayload) }
    });
    if (!error && data) {
      settings.value = cloneSettings(data);
      window.$message?.success('向量库配置已保存');
      return true;
    }
    return false;
  } finally {
    saving.value = false;
  }
}

async function testConnection(item: Api.Admin.VectorStoreProvider) {
  testing.value = item.provider as ProviderKey;
  const { error, data } = await request<{ success: boolean; message: string }>({
    url: `/admin/vector-stores/${item.provider}/test`,
    method: 'post',
    data: { endpoint: item.endpoint, credential: item.credentialInput?.trim() || '' }
  });
  if (!error && data?.success) window.$message?.success(`${item.displayName} 连接测试通过`);
  testing.value = null;
}

async function startMigration() {
  if (!milvusEnabled.value || !milvusActive.value || migrating.value) return;
  migrating.value = true;
  try {
    // The switch edits the in-memory form only. Persist it before starting the
    // server-side task so the migration worker observes the same enabled state.
    if (!(await saveSettings())) return;
    if (!milvusActive.value) {
      window.$message?.error('Milvus 适配器未就绪，请先检查连接配置');
      return;
    }

    const { error, data } = await request<Api.Admin.VectorStoreMigration>({
      url: '/admin/vector-stores/migration',
      method: 'post',
      data: { targetProvider: 'milvus' }
    });
    if (!error && data) {
      migration.value = data;
      window.$message?.success(`迁移任务已提交（任务 ${data.id}）`);
      await loadSettings();
    }
  } finally {
    migrating.value = false;
  }
}

async function switchToMilvus() {
  if (!settings.value || !milvusEnabled.value || !migrationReady.value) return;
  switching.value = true;
  const { error, data } = await request<Api.Admin.VectorStoreSettings>({
    url: '/admin/vector-stores/runtime',
    method: 'put',
    data: {
      readProvider: 'milvus',
      writeProvider: 'milvus',
      dualWrite: false,
      shadowProvider: null,
      migrationStatus: 'SUCCEEDED'
    }
  });
  if (!error && data) {
    settings.value = cloneSettings(data);
    window.$message?.success('已切换到 Milvus 检索与写入');
  }
  switching.value = false;
}

function migrationStatusLabel(status?: string) {
  return (
    (
      { IDLE: '未迁移', PENDING: '等待执行', RUNNING: '迁移中', SUCCEEDED: '迁移完成', FAILED: '迁移失败' } as Record<
        string,
        string
      >
    )[status || ''] ||
    status ||
    '未知'
  );
}

function providerStatus(item: Api.Admin.VectorStoreProvider) {
  if (!item.enabled) return { type: 'default' as const, label: '未启用' };
  if (!item.active) return { type: 'warning' as const, label: '已启用，未就绪' };
  return { type: 'success' as const, label: '运行中' };
}

onMounted(loadSettings);
</script>

<template>
  <PageFrame title="向量库" description="配置向量检索引擎，并控制 Milvus 的启用与切换" icon="carbon:network-3">
    <NSpin :show="loading">
      <section v-if="settings" class="vector-store-page">
        <NAlert type="info" :bordered="false" class="mb-4">
          启用 Milvus 只会加载并验证适配器；完成迁移后，点击“切换到 Milvus”才会改变线上检索路由。
        </NAlert>

        <div class="provider-grid">
          <article v-for="item in providers" :key="item.provider" class="provider-card">
            <div class="provider-header">
              <div>
                <div class="provider-title">{{ item.displayName }}</div>
                <div class="provider-code">{{ item.provider }}</div>
              </div>
              <NSpace align="center">
                <NTag :type="providerStatus(item).type" size="small">{{ providerStatus(item).label }}</NTag>
                <NSwitch v-model:value="item.enabled" />
              </NSpace>
            </div>

            <div class="field-grid">
              <label>
                <span>连接地址</span>
                <NInput v-model:value="item.endpoint" />
              </label>
              <label>
                <span>数据库</span>
                <NInput v-model:value="item.databaseName" placeholder="default" />
              </label>
              <label>
                <span>集合名称</span>
                <NInput v-model:value="item.collectionName" placeholder="自动生成" />
              </label>
              <label>
                <span>向量维度</span>
                <NInputNumber v-model:value="item.dimension" :min="1" class="w-full" />
              </label>
              <label>
                <span>度量类型</span>
                <NSelect
                  v-model:value="item.metricType"
                  :options="[
                    { label: 'COSINE', value: 'COSINE' },
                    { label: 'IP', value: 'IP' },
                    { label: 'L2', value: 'L2' }
                  ]"
                />
              </label>
              <label>
                <span>Embedding 模型版本</span>
                <NInput v-model:value="item.modelVersion" placeholder="aliyun:text-embedding-v4:2048" />
              </label>
              <label class="full-width">
                <span>访问凭证</span>
                <NInput
                  v-model:value="item.credentialInput"
                  type="password"
                  show-password-on="click"
                  :placeholder="item.credentialMasked || '无凭证（留空）'"
                />
              </label>
            </div>

            <div class="provider-actions">
              <NButton size="small" secondary :loading="testing === item.provider" @click="testConnection(item)">
                测试连接
              </NButton>
            </div>
          </article>
        </div>

        <section class="runtime-card">
          <div class="runtime-header">
            <div>
              <div class="section-title">运行路由</div>
              <div class="section-description">
                读取和写入路由独立保存。点击迁移时会先保存当前向量库配置，再提交迁移任务。
              </div>
            </div>
            <NButton type="primary" :loading="saving" @click="saveSettings">保存向量库配置</NButton>
          </div>
          <div class="runtime-grid">
            <div>
              <span>读取</span>
              <strong>{{ runtime?.readProvider === 'milvus' ? 'Milvus' : 'Elasticsearch' }}</strong>
            </div>
            <div>
              <span>写入</span>
              <strong>{{ runtime?.writeProvider === 'milvus' ? 'Milvus' : 'Elasticsearch' }}</strong>
            </div>
            <div>
              <span>迁移状态</span>
              <NTag
                :type="migrationReady ? 'success' : runtime?.migrationStatus === 'FAILED' ? 'error' : 'warning'"
                size="small"
              >
                {{ migrationStatusLabel(runtime?.migrationStatus) }}
              </NTag>
            </div>
          </div>
          <div class="runtime-actions">
            <NButton
              secondary
              :loading="migrating"
              :disabled="!milvusEnabled || !milvusActive || migrating"
              @click="startMigration"
            >
              迁移 ES 向量到 Milvus
            </NButton>
            <NButton
              type="primary"
              :loading="switching"
              :disabled="!milvusEnabled || !migrationReady || runtime?.readProvider === 'milvus'"
              @click="switchToMilvus"
            >
              切换到 Milvus
            </NButton>
          </div>
          <div v-if="migration" class="migration-result">
            最近任务 #{{ migration.id }}：{{ migrationStatusLabel(migration.status) }}，成功
            {{ migration.successCount }} / {{ migration.totalCount }} 条
            <span v-if="migration.lastError">（{{ migration.lastError }}）</span>
          </div>
        </section>
      </section>
      <NEmpty v-else description="暂未加载到向量库配置" />
    </NSpin>
  </PageFrame>
</template>

<style scoped lang="scss">
.vector-store-page {
  @apply min-w-0;
}
.provider-grid {
  @apply grid gap-4 xl:grid-cols-2;
}
.provider-card,
.runtime-card {
  @apply rounded-8px border border-[rgb(var(--zhishu-border-color))] bg-container p-5;
}
.provider-header,
.runtime-header {
  @apply mb-4 flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between;
}
.provider-title,
.section-title {
  @apply text-sm font-semibold text-base-text;
}
.provider-code {
  @apply mt-1 text-xs uppercase tracking-0.08em text-base-text opacity-60;
}
.field-grid {
  @apply grid gap-3 sm:grid-cols-2;
}
.field-grid label {
  @apply block;
}
.field-grid label span,
.runtime-grid span {
  @apply mb-2 block text-xs font-semibold uppercase tracking-0.08em text-base-text opacity-60;
}
.full-width {
  @apply sm:col-span-2;
}
.provider-actions,
.runtime-actions {
  @apply mt-4 flex flex-wrap justify-end gap-3;
}
.runtime-card {
  @apply mt-4;
}
.section-description {
  @apply mt-1 text-xs text-base-text opacity-70;
}
.runtime-grid {
  @apply grid gap-3 sm:grid-cols-3;
}
.runtime-grid strong {
  @apply block text-sm text-base-text;
}
.migration-result {
  @apply mt-4 rounded-8px bg-layout px-3 py-2 text-xs text-base-text opacity-80;
}
</style>
