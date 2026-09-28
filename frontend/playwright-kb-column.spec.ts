import { test, expect } from '@playwright/test';

const token = process.env.PAI_TOKEN || '';

test('knowledge base column visibility', async ({ page }) => {
  await page.goto('http://127.0.0.1:9529/login', { waitUntil: 'domcontentloaded' });
  await page.evaluate(value => {
    localStorage.setItem('token', value);
  }, token);

  await page.goto('http://127.0.0.1:9529/knowledge-base', { waitUntil: 'networkidle' });
  const pageFrame = page.locator('.page-frame');
  await expect(pageFrame.getByRole('heading', { name: '知识库', exact: true })).toBeVisible();
  await expect(page.getByText('文件列表')).toBeVisible();
  const table = page.locator('.n-data-table');
  await expect(table.getByText('状态', { exact: true })).toBeVisible();
  await expect(table.getByText('处理详情', { exact: true })).toBeVisible();

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(pageFrame.getByRole('heading', { name: '知识库', exact: true })).toBeVisible();
  await expect(table).toBeVisible();
  const tableWrapper = table.locator('.n-data-table-wrapper');
  await expect(tableWrapper).toBeVisible();
  await expect(table.getByText('状态', { exact: true })).toBeVisible();
  await expect(table.getByText('处理详情', { exact: true })).toBeVisible();
  const scrollDistance = await tableWrapper.evaluate(element => {
    element.scrollLeft = element.scrollWidth;
    return element.scrollLeft;
  });
  expect(scrollDistance).toBeGreaterThan(0);
  await page.setViewportSize({ width: 1280, height: 900 });

  const tableText = await table.innerText();
  console.log(tableText);
});
