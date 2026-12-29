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

async function signIn(page: import('@playwright/test').Page, username: string, password: string) {
  await page.goto('/');
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/auth\/realms\/library\/protocol\/openid-connect\/auth/);
  await page.locator('#username').fill(username);
  await page.locator('#password').fill(password);
  await page.locator('#kc-login').click();
  await expect(page).toHaveURL(/\/$/);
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

test('login as member and view catalog', async ({ page }) => {
  await signIn(page, 'member1', 'member-demo-pass');

  await expect(page.getByTestId('auth-user')).toHaveText('member1');
  await expect(page.getByTestId('auth-role')).toHaveText('member');
  await expect(page.getByRole('heading', { level: 1, name: 'Library catalog' })).toBeVisible();
  await expect(page.getByRole('link', { name: /Clean Code/ })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Add a book' })).toHaveCount(0);

  await page.getByRole('button', { name: 'Sign out' }).click();
  const confirmLogout = page.locator('#kc-logout');
  if (await confirmLogout.isVisible().catch(() => false)) {
    await confirmLogout.click();
  }
  await expect(page.getByRole('button', { name: 'Sign in' })).toBeVisible();
  await expect(page.getByTestId('auth-user')).toHaveCount(0);
});

test('librarian creates a Book', async ({ page }) => {
  const unique = Date.now() + 500;
  const title = `Librarian Pick ${unique}`;
  const isbn = isbn13From(String(unique));

  await signIn(page, 'librarian1', 'librarian-demo-pass');

  await expect(page.getByTestId('auth-user')).toHaveText('librarian1');
  await expect(page.getByTestId('auth-role')).toHaveText('librarian');
  await expect(page.getByRole('heading', { name: 'Add a book' })).toBeVisible();

  await page.getByLabel('Title').fill(title);
  await page.getByLabel('Author').fill('Jane Curator');
  await page.getByLabel('ISBN').fill(isbn);
  await page.getByLabel('Subject').fill('Library Science');
  await page.getByLabel('Description').fill('Created through the librarian form');
  await page.getByRole('button', { name: 'Create book' }).click();

  await expect(page.getByRole('status')).toContainText('Book added to the catalog');
  await expect(page.getByRole('link', { name: new RegExp(title) })).toBeVisible();
  await expect(page.getByRole('link', { name: new RegExp(title) })).toContainText('3 of 3 copies available');
});

test('book created via API appears in the catalog after refresh', async ({ page, request }) => {
  const unique = Date.now();
  const title = `Integration Patterns ${unique}`;
  const isbn = isbn13From(String(unique));

  const tokenResponse = await request.post('/auth/realms/library/protocol/openid-connect/token', {
    form: {
      grant_type: 'password',
      client_id: 'library-spa',
      username: 'librarian1',
      password: 'librarian-demo-pass',
    },
  });
  expect(tokenResponse.ok()).toBe(true);
  const { access_token: accessToken } = (await tokenResponse.json()) as { access_token: string };
  expect(accessToken).toBeTruthy();

  const response = await request.post('/api/catalog/books', {
    headers: { Authorization: `Bearer ${accessToken}` },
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

test('catalog writes require a valid token at the gateway', async ({ request }) => {
  const payload = {
    title: 'Unauthorized Attempt',
    author: 'Nobody',
    isbn: isbn13From('978000000000'),
    subject: 'Security',
  };

  const anonymous = await request.post('/api/catalog/books', { data: payload });
  expect(anonymous.status()).toBe(401);

  const forged = await request.post('/api/catalog/books', {
    headers: { Authorization: 'Bearer not-a-real-token' },
    data: payload,
  });
  expect(forged.status()).toBe(401);
});

test('partner catalog route requires a valid API key and serves reads without a user JWT', async ({ request }) => {
  const partnerKey = process.env.PARTNER_API_KEY;
  expect(partnerKey, 'PARTNER_API_KEY must be set (use make test-e2e)').toBeTruthy();

  const missing = await request.get('/partner/catalog/books');
  expect(missing.status()).toBe(401);

  const invalid = await request.get('/partner/catalog/books', {
    headers: { 'X-API-Key': 'not-a-valid-partner-key' },
  });
  expect(invalid.status()).toBe(401);

  const valid = await request.get('/partner/catalog/books', {
    headers: { 'X-API-Key': partnerKey! },
  });
  expect(valid.status()).toBe(200);
  const books = (await valid.json()) as Array<{ title: string; isbn: string }>;
  expect(Array.isArray(books)).toBe(true);
  expect(books.some((book) => book.title === 'Clean Code')).toBe(true);
  expect(books.every((book) => typeof book.isbn === 'string')).toBe(true);
});

test('public catalog API is rate limited through Kong and recovers after the window', async ({ request }) => {
  // Separate this burst from any per-second window consumed by earlier journeys.
  await new Promise((resolve) => setTimeout(resolve, 1100));
  const before = await request.get('/api/catalog/books');
  expect(before.status()).toBe(200);

  const burst = await Promise.all(
    Array.from({ length: 60 }, () => request.get('/api/catalog/books')),
  );
  const statuses = burst.map((response) => response.status());
  expect(statuses.filter((status) => status === 200).length).toBeGreaterThan(0);
  expect(statuses.filter((status) => status === 429).length).toBeGreaterThan(0);

  await new Promise((resolve) => setTimeout(resolve, 1200));
  const after = await request.get('/api/catalog/books');
  expect(after.status()).toBe(200);
});
