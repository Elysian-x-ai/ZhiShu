<script setup lang="ts">
import SvgIcon from '@/components/custom/svg-icon.vue';

defineOptions({ name: 'PageFrame' });

interface Props {
  title: string;
  description?: string;
  icon?: string;
}

defineProps<Props>();
</script>

<template>
  <div class="page-frame min-h-0 flex flex-col gap-16px">
    <header class="flex flex-wrap items-start justify-between gap-16px px-2px">
      <div class="min-w-0 flex items-start gap-12px">
        <div v-if="icon" class="mt-2px h-36px w-36px flex flex-none items-center justify-center rounded-8px bg-primary bg-opacity-10 text-primary">
          <SvgIcon :icon="icon" class="text-20px" />
        </div>
        <div class="min-w-0">
          <h1 class="m-0 text-22px text-base-text font-650 leading-30px lt-sm:text-20px">{{ title }}</h1>
          <p v-if="description" class="m-0 mt-4px max-w-720px text-13px text-base-text opacity-70 leading-20px">
            {{ description }}
          </p>
        </div>
      </div>
      <div class="ml-auto flex max-w-full items-center justify-end gap-8px lt-sm:ml-0 lt-sm:w-full lt-sm:flex-col lt-sm:items-stretch lt-sm:justify-start">
        <slot name="toolbar" />
      </div>
    </header>
    <slot />
  </div>
</template>

<style scoped>
.page-frame {
  container-type: inline-size;
}
</style>
