import { test, expect } from '@playwright/test';

const token = process.env.PAI_TOKEN || '';

test('knowledge base column visibility', async ({ page }) => {
  await page.goto('http://127.0.0.1:9529/login', { waitUntil: 'domcontentloaded' });
  await page.evaluate(value => {
    localStorage.setItem('token', value);
  }, token);

  await page.goto('http://127.0.0.1:9529/knowledge-base', { waitUntil: 'networkidle' });
  await expect(page.getByRole('heading', { name: '知识库' })).toBeVisible();
  await expect(page.getByText('文件列表')).toBeVisible();
  await expect(page.getByText('状态')).toBeVisible();
  await expect(page.getByText('处理详情')).toBeVisible();

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.getByRole('heading', { name: '知识库' })).toBeVisible();
  await page.setViewportSize({ width: 1280, height: 900 });

  const tableText = await page.locator('.n-data-table').innerText();
  console.log(tableText);
});
