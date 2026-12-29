import { expect, test } from '@playwright/test';

async function signIn(page: import('@playwright/test').Page, username: string, password: string) {
  await page.goto('/');
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/auth\/realms\/library\/protocol\/openid-connect\/auth/);
  await page.locator('#username').fill(username);
  await page.locator('#password').fill(password);
  await page.locator('#kc-login').click();
  await expect(page).toHaveURL(/\/$/);
}

test('signed-in member views own profile with decrypted contact details', async ({ page }) => {
  await signIn(page, 'member1', 'member-demo-pass');

  await expect(page.getByRole('link', { name: 'Members' })).toHaveCount(0);
  await page.getByRole('link', { name: 'Profile' }).click();
  await expect(page).toHaveURL(/\/profile$/);
  await expect(page.getByRole('heading', { level: 1, name: 'Your profile' })).toBeVisible();
  await expect(page.getByTestId('profile-display-name')).toHaveText('Maya Member');
  await expect(page.getByTestId('profile-username')).toHaveText('member1');
  await expect(page.getByTestId('profile-status')).toHaveText('ACTIVE');
  await expect(page.getByTestId('profile-email')).toHaveText('member1@library.test');
  await expect(page.getByTestId('profile-phone')).toHaveText('+1-555-0100');
  await expect(page.getByTestId('profile-address')).toHaveText('1 Library Lane, Springfield');
});

test('librarian lists members and suspends then reactivates a member', async ({ page, request }) => {
  const unique = `e2e${Date.now()}`;
  const email = `${unique}@library.test`;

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

  const created = await request.post('/api/members', {
    headers: { Authorization: `Bearer ${accessToken}` },
    data: {
      username: unique,
      displayName: 'E2E Member',
      email,
      phone: '+1-555-0199',
      address: '2 Test Street',
    },
  });
  expect(created.status()).toBe(201);

  await signIn(page, 'librarian1', 'librarian-demo-pass');
  await expect(page.getByRole('link', { name: 'Members' })).toBeVisible();
  await page.getByRole('link', { name: 'Members' }).click();
  await expect(page).toHaveURL(/\/members$/);
  await expect(page.getByRole('heading', { level: 1, name: 'Members' })).toBeVisible();

  const row = page.getByTestId(`member-row-${unique}`);
  await expect(row).toBeVisible();
  await expect(row.getByTestId(`member-status-${unique}`)).toHaveText('ACTIVE');

  await row.getByRole('button', { name: `Suspend ${unique}` }).click();
  await expect(row.getByTestId(`member-status-${unique}`)).toHaveText('SUSPENDED');

  await row.getByRole('button', { name: `Reactivate ${unique}` }).click();
  await expect(row.getByTestId(`member-status-${unique}`)).toHaveText('ACTIVE');
});

test('member management endpoints reject anonymous callers at the gateway', async ({ request }) => {
  const anonymousList = await request.get('/api/members');
  expect(anonymousList.status()).toBe(401);

  const anonymousProfile = await request.get('/api/members/me');
  expect(anonymousProfile.status()).toBe(401);
});
