<script setup lang="ts">
import { $t } from '@/locales';

defineOptions({
  name: 'GlobalLogo'
});

interface Props {
  /** Whether to show the title */
  showTitle?: boolean;
}

withDefaults(defineProps<Props>(), {
  showTitle: true
});
</script>

<template>
  <RouterLink to="/" class="global-logo-link w-full flex-center nowrap-hidden">
    <SystemLogo :show-wordmark="showTitle" :show-subtitle="showTitle" class="global-logo text-primary" />
  </RouterLink>
</template>

<style scoped>
.global-logo {
  font-size: 32px;
}

.global-logo-link {
  container-type: inline-size;
}

.global-logo :deep(.system-logo__title) {
  font-size: 16px;
  font-weight: 700;
}

@container (max-width: 155px) {
  .global-logo :deep(.system-logo__subtitle) {
    display: none;
  }
}
</style>
