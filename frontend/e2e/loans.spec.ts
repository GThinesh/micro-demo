import { expect, test, type Page } from '@playwright/test';

function isbn13From(seed: string): string {
  const base = `978${seed.replace(/\D/g, '').padStart(9, '0').slice(-9)}`;
  let sum = 0;
  for (let i = 0; i < 12; i++) {
    sum += Number(base[i]) * (i % 2 === 0 ? 1 : 3);
  }
  const check = (10 - (sum % 10)) % 10;
  return `${base}${check}`;
}

async function signIn(page: Page, username: string, password: string) {
  await page.goto('/');
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/auth\/realms\/library\/protocol\/openid-connect\/auth/);
  await page.locator('#username').fill(username);
  await page.locator('#password').fill(password);
  await page.locator('#kc-login').click();
  await expect(page).toHaveURL(/\/$/);
}

test('member borrows a book from the detail page and returns it from My loans', async ({ page, request }) => {
  const unique = Date.now();
  const title = `Borrow Journey ${unique}`;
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

  const created = await request.post('/api/catalog/books', {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: {
      title,
      author: 'Borrow Author',
      isbn,
      subject: 'Circulation',
      description: 'Created for the borrow-and-return journey',
    },
  });
  expect(created.status()).toBe(201);
  const book = (await created.json()) as { id: string };

  await signIn(page, 'member1', 'member-demo-pass');

  await page.goto(`/books/${book.id}`);
  await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible();
  await expect(page.getByText('3 of 3 copies available')).toBeVisible();

  await page.getByTestId('borrow-button').click();
  await expect(page.getByTestId('borrow-status')).toContainText('Book borrowed');
  await expect(page.getByText('2 of 3 copies available')).toBeVisible();

  await page.getByRole('link', { name: 'My loans' }).click();
  await expect(page).toHaveURL(/\/loans$/);
  await expect(page.getByRole('heading', { level: 1, name: 'My loans' })).toBeVisible();

  const row = page.locator('tr', { hasText: title });
  await expect(row).toBeVisible();
  await expect(row).toContainText('Borrow Author');
  await expect(row.getByTestId(/^loan-status-/)).toHaveText('ACTIVE');
  await expect(row.getByTestId(/^loan-due-/)).not.toBeEmpty();

  await row.getByRole('button', { name: `Return ${title}` }).click();
  await expect(page.locator('tr', { hasText: title }).getByTestId(/^loan-status-/)).toHaveText('RETURNED');
  await expect(page.locator('tr', { hasText: title }).getByRole('button', { name: `Return ${title}` }))
    .toHaveCount(0);

  await page.goto(`/books/${book.id}`);
  await expect(page.getByText('3 of 3 copies available')).toBeVisible();
});

test('anonymous visitors see a sign-in hint and circulation API calls require a token', async ({ page, request }) => {
  await page.goto('/');
  await page.getByRole('link', { name: /Clean Code/ }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Clean Code' })).toBeVisible();
  await expect(page.getByText('Sign in to borrow this book.')).toBeVisible();
  await expect(page.getByTestId('borrow-button')).toHaveCount(0);

  const anonymousBorrow = await request.post('/api/circulation/loans', {
    data: { bookId: '11111111-1111-1111-1111-111111111111' },
  });
  expect(anonymousBorrow.status()).toBe(401);

  const anonymousLoans = await request.get('/api/circulation/loans');
  expect(anonymousLoans.status()).toBe(401);
});
