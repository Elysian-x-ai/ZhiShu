<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { SimpleScrollbar } from '@sa/materials';
import type { MenuMixedOption } from 'naive-ui/es/menu/src/interface';
import { GLOBAL_SIDER_MENU_ID } from '@/constants/app';
import { useAppStore } from '@/store/modules/app';
import { useThemeStore } from '@/store/modules/theme';
import { useRouteStore } from '@/store/modules/route';
import { useRouterPush } from '@/hooks/common/router';
import { useMenu } from '../../../context';

defineOptions({
  name: 'VerticalMenu'
});

const route = useRoute();
const appStore = useAppStore();
const themeStore = useThemeStore();
const routeStore = useRouteStore();
const { routerPushByKeyWithMetaQuery } = useRouterPush();
const { selectedKey } = useMenu();

const inverted = computed(() => !themeStore.darkMode && themeStore.sider.inverted);

const menuGroups = [
  { key: 'workspace', label: { zh: '工作区', en: 'Workspace' }, menuKeys: ['chat', 'knowledge-base'] },
  { key: 'account', label: { zh: '账户', en: 'Account' }, menuKeys: ['personal-center', 'recharge'] },
  {
    key: 'management',
    label: { zh: '管理', en: 'Management' },
    menuKeys: [
      'chat-history',
      'user',
      'org-tag',
      'model-provider',
      'vector-store',
      'usage-monitor',
      'invite-code',
      'recharge-manage'
    ]
  }
];

const groupedMenus = computed<MenuMixedOption[]>(() => {
  const menus = routeStore.menus;
  const consumed = new Set<string>();
  const useChinese = appStore.locale === 'zh-CN';
  const groups: MenuMixedOption[] = menuGroups
    .map(group => {
      const children = group.menuKeys
        .map(key => menus.find(menu => menu.key === key))
        .filter((menu): menu is App.Global.Menu => Boolean(menu));

      children.forEach(menu => consumed.add(menu.key));

      return {
        type: 'group' as const,
        key: `menu-group-${group.key}`,
        label: useChinese ? group.label.zh : group.label.en,
        children
      };
    })
    .filter(group => group.children.length > 0);

  const ungrouped = menus.filter(menu => !consumed.has(menu.key));
  return [...groups, ...ungrouped];
});

const expandedKeys = ref<string[]>([]);

function updateExpandedKeys() {
  if (appStore.siderCollapse || !selectedKey.value) {
    expandedKeys.value = [];
    return;
  }
  expandedKeys.value = routeStore.getSelectedMenuKeyPath(selectedKey.value);
}

watch(
  () => route.name,
  () => {
    updateExpandedKeys();
  },
  { immediate: true }
);
</script>

<template>
  <Teleport :to="`#${GLOBAL_SIDER_MENU_ID}`">
    <SimpleScrollbar class="relative">
      <NMenu
        v-model:expanded-keys="expandedKeys"
        class="sider-menu"
        mode="vertical"
        :value="selectedKey"
        :collapsed="appStore.siderCollapse"
        :collapsed-width="themeStore.sider.collapsedWidth"
        :collapsed-icon-size="22"
        :options="groupedMenus"
        :inverted="inverted"
        :indent="18"
        @update:value="routerPushByKeyWithMetaQuery"
      />
      <MenuToggler
        v-if="!appStore.isMobile"
        class="absolute bottom-0 w-full"
        :collapsed="appStore.siderCollapse"
        @click="appStore.toggleSiderCollapse"
      />
    </SimpleScrollbar>
  </Teleport>
</template>

<style scoped>
:deep(.n-menu-item-content:focus-visible),
:deep(.n-menu-item-content-header:focus-visible) {
  outline: 2px solid rgb(var(--primary-color));
  outline-offset: -2px;
}

:deep(.n-menu-item-content-header) {
  display: flex;
  align-items: center;
  min-height: 42px;
  border-radius: 8px;
}

:deep(.n-menu-item-group-title) {
  padding: 18px 16px 8px;
  color: rgb(var(--base-text-color) / 0.72);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.04em;
  text-transform: uppercase;
}

@media (max-height: 760px) and (min-width: 769px) {
  :deep(.n-menu-item-group-title) {
    padding-top: 10px;
    padding-bottom: 4px;
  }

  :deep(.n-menu-item-content-header) {
    min-height: 36px;
  }

  :deep(.n-menu-item),
  :deep(.n-menu-item-content) {
    height: 36px;
  }
}
</style>
