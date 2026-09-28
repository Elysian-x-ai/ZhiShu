<script lang="ts" setup>
defineOptions({ name: 'SystemLogo' });

interface Props {
  showWordmark?: boolean;
  showSubtitle?: boolean;
}

withDefaults(defineProps<Props>(), {
  showWordmark: false,
  showSubtitle: false
});
</script>

<template>
  <span class="system-logo">
    <icon-local-logo class="system-logo__mark" />
    <span v-if="showWordmark" class="system-logo__wordmark">
      <span class="system-logo__title">{{ $t('system.title') }}</span>
      <span v-if="showSubtitle" class="system-logo__subtitle">ZHISHU WORKSPACE</span>
    </span>
  </span>
</template>

<style scoped>
.system-logo {
  display: inline-flex;
  align-items: center;
  min-width: 0;
}

.system-logo__mark {
  flex: none;
  width: 1em;
  height: 1em;
}

.system-logo__wordmark {
  display: inline-flex;
  min-width: 0;
  flex-direction: column;
  margin-left: 0.5em;
  line-height: 1.1;
}

.system-logo__title {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.system-logo__subtitle {
  margin-top: 3px;
  overflow: hidden;
  color: rgb(var(--base-text-color) / 0.55);
  font-size: 9px;
  font-weight: 600;
  letter-spacing: 0;
  white-space: nowrap;
}
</style>
