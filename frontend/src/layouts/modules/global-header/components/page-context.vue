<script setup lang="ts">
import { computed } from 'vue';
import { useRoute } from 'vue-router';
import { $t } from '@/locales';

defineOptions({
  name: 'PageContext'
});

interface Props {
  title?: string;
  icon?: string;
}

const props = defineProps<Props>();
const route = useRoute();

const resolvedTitle = computed(() => {
  if (props.title) return props.title;

  const { i18nKey, title } = route.meta;
  return i18nKey ? $t(i18nKey) : title;
});

const resolvedIcon = computed(() => props.icon || route.meta.icon);
</script>

<template>
  <div
    class="page-context min-w-0 flex items-center gap-10px"
    role="heading"
    aria-level="1"
    :aria-label="resolvedTitle"
  >
    <SvgIcon v-if="resolvedIcon" :icon="resolvedIcon" aria-hidden="true" class="text-20px text-primary" />
    <span class="page-context__title truncate text-16px font-semibold">{{ resolvedTitle }}</span>
  </div>
</template>

<style scoped>
.page-context {
  min-height: 36px;
}

.page-context__title {
  color: rgb(var(--base-text-color));
}
</style>
