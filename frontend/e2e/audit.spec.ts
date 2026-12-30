import { expect, test, type APIRequestContext, type Page } from '@playwright/test';

function isbn13From(seed: string): string {
  const base = `978${seed.replace(/\D/g, '').padStart(9, '0').slice(-9)}`;
  let sum = 0;
  for (let i = 0; i < 12; i++) {
    sum += Number(base[i]) * (i % 2 === 0 ? 1 : 3);
  }
  const check = (10 - (sum % 10)) % 10;
  return `${base}${check}`;
}

async function pause(ms = 300): Promise<void> {
  await new Promise((resolve) => setTimeout(resolve, ms));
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

async function passwordToken(request: APIRequestContext, username: string, password: string): Promise<string> {
  await pause();
  const response = await request.post('/auth/realms/library/protocol/openid-connect/token', {
    form: {
      grant_type: 'password',
      client_id: 'library-spa',
      username,
      password,
    },
  });
  expect(response.ok()).toBe(true);
  const body = (await response.json()) as { access_token: string };
  return body.access_token;
}

test('librarian lists the hash-chained audit log, verifies it and writes a MinIO anchor', async ({
  page,
  request,
}) => {
  const unique = Date.now();
  const title = `Audit Journey ${unique}`;
  const librarianToken = await passwordToken(request, 'librarian1', 'librarian-demo-pass');
  const memberToken = await passwordToken(request, 'member1', 'member-demo-pass');

  await pause();
  const created = await request.post('/api/catalog/books', {
    headers: { Authorization: `Bearer ${librarianToken}` },
    data: {
      title,
      author: 'Audit Author',
      isbn: isbn13From(String(unique)),
      subject: 'Audit',
      description: 'Created for the audit log journey',
    },
  });
  expect(created.status(), await created.text()).toBe(201);
  const bookId = ((await created.json()) as { id: string }).id;

  await pause();
  const borrowed = await request.post('/api/circulation/loans', {
    headers: { Authorization: `Bearer ${memberToken}` },
    data: { bookId },
  });
  expect(borrowed.status(), await borrowed.text()).toBe(201);
  const loanId = ((await borrowed.json()) as { id: string }).id;

  try {
    await signIn(page, 'librarian1', 'librarian-demo-pass');
    await page.getByRole('link', { name: 'Audit', exact: true }).click();
    await expect(page).toHaveURL(/\/audit$/);
    await expect(page.getByRole('heading', { level: 1, name: 'Audit log' })).toBeVisible();
    await expect(page.getByTestId('audit-table')).toContainText('loan.borrowed');
    await expect(page.getByTestId('audit-table')).toContainText(loanId.slice(0, 8));

    await page.getByTestId('audit-verify-button').click();
    const result = page.getByTestId('audit-verify-result');
    await expect(result).toBeVisible();
    await expect(result).toHaveAttribute('data-valid', 'true');
    await expect(result).toContainText('Audit chain is valid');

    await page.getByTestId('audit-anchor-button').click();
    const anchor = page.getByTestId('audit-anchor-result');
    await expect(anchor).toBeVisible();
    await expect(anchor).toContainText('audit-anchors/');
  } finally {
    await pause();
    await request.post(`/api/circulation/loans/${loanId}/return`, {
      headers: { Authorization: `Bearer ${memberToken}` },
    });
  }
});
