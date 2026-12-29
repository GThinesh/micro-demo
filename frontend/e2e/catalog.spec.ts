import { expect, test } from '@playwright/test';

function isbn13From(seed: string): string {
  const base = `978${seed.replace(/\D/g, '').padStart(9, '0').slice(-9)}`;
  let sum = 0;
  for (let i = 0; i < 12; i++) {
    sum += Number(base[i]) * (i % 2 === 0 ? 1 : 3);
  }
  const check = (10 - (sum % 10)) % 10;
  return `${base}${check}`;
}

test('browse catalog and view book availability', async ({ page }) => {
  await page.goto('/');

  await expect(page.getByRole('heading', { level: 1, name: 'Library catalog' })).toBeVisible();

  const cleanCode = page.getByRole('link', { name: /Clean Code/ });
  await expect(cleanCode).toBeVisible();
  await expect(cleanCode).toContainText('2 of 3 copies available');
  await expect(page.getByRole('link', { name: /The Library Book/ })).toContainText('All 2 copies on loan');

  await cleanCode.click();

  await expect(page).toHaveURL(/\/books\/11111111-1111-1111-1111-111111111111$/);
  await expect(page.getByRole('heading', { level: 1, name: 'Clean Code' })).toBeVisible();
  await expect(page.getByText('2 of 3 copies available')).toBeVisible();
  await expect(page.getByText('CC-001')).toBeVisible();
  await expect(page.getByText('On loan')).toBeVisible();
});

test('book created via API appears in the catalog after refresh', async ({ page, request }) => {
  const unique = Date.now();
  const title = `Integration Patterns ${unique}`;
  const isbn = isbn13From(String(unique));

  const response = await request.post('/api/catalog/books', {
    data: {
      title,
      author: 'Test Author',
      isbn,
      subject: 'Software Engineering',
      description: 'Created by the Playwright journey',
    },
  });
  expect(response.status()).toBe(201);

  await page.goto('/');
  await page.reload();

  await expect(page.getByRole('link', { name: new RegExp(title) })).toBeVisible();
  await expect(page.getByRole('link', { name: new RegExp(title) })).toContainText('3 of 3 copies available');
});
