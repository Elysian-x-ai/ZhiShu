<script setup lang="ts">
import { computed } from 'vue';
import { useFullscreen } from '@vueuse/core';
import { useRoute } from 'vue-router';
import { GLOBAL_HEADER_MENU_ID } from '@/constants/app';
import { useAppStore } from '@/store/modules/app';
import { useThemeStore } from '@/store/modules/theme';
import GlobalSearch from '../global-search/index.vue';
import GlobalLogo from '../global-logo/index.vue';
import PageContext from './components/page-context.vue';
import UserAvatar from './components/user-avatar.vue';

defineOptions({
  name: 'GlobalHeader'
});

interface Props {
  /** Whether to show the menu toggler */
  showMenuToggler?: App.Global.HeaderProps['showMenuToggler'];
}

defineProps<Props>();

const appStore = useAppStore();
const themeStore = useThemeStore();
const route = useRoute();
const { isFullscreen, toggle } = useFullscreen();

const pageContext = computed(() => ({
  title: route.meta.i18nKey ? undefined : route.meta.title,
  icon: route.meta.icon
}));
</script>

<template>
  <DarkModeContainer class="global-header h-full flex-y-center justify-between bg-transparent px-16px sm:px-24px">
    <div class="min-w-0 flex flex-1 items-center gap-12px">
      <MenuToggler
        v-if="showMenuToggler && appStore.isMobile"
        :collapsed="appStore.siderCollapse"
        @click="appStore.toggleSiderCollapse"
      />
      <GlobalLogo class="global-header__logo h-full w-auto" :show-title="!appStore.isMobile" />
      <PageContext v-if="!appStore.isMobile" v-bind="pageContext" />
      <div :id="GLOBAL_HEADER_MENU_ID" class="min-w-0 flex-1" aria-label="Primary navigation"></div>
    </div>
    <div class="h-full flex shrink-0 items-center gap-4px sm:gap-8px">
      <div id="header-extra" class="h-full flex items-center"></div>
      <GlobalSearch />
      <FullScreen v-if="!appStore.isMobile" :full="isFullscreen" @click="toggle" />
      <LangSwitch
        v-if="themeStore.header.multilingual.visible"
        :lang="appStore.locale"
        :lang-options="appStore.localeOptions"
        @change-lang="appStore.changeLocale"
      />
      <ThemeSchemaSwitch
        :theme-schema="themeStore.themeScheme"
        :is-dark="themeStore.darkMode"
        @switch="themeStore.toggleThemeScheme"
      />
      <UserAvatar />
    </div>
  </DarkModeContainer>
</template>

<style scoped>
.global-header {
  border-bottom: 1px solid rgb(var(--zhishu-border-color) / 0.8);
}

.global-header__logo {
  font-size: 26px;
}
</style>
