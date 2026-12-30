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

async function createBook(request: APIRequestContext, token: string, title: string): Promise<string> {
  await pause();
  const created = await request.post('/api/catalog/books', {
    headers: { Authorization: `Bearer ${token}` },
    data: {
      title,
      author: 'Holds Author',
      isbn: isbn13From(String(Date.now())),
      subject: 'Holds',
      description: 'Created for the holds and waitlist journey',
    },
  });
  expect(created.status(), await created.text()).toBe(201);
  return ((await created.json()) as { id: string }).id;
}

interface BookCopy {
  id: string;
  barcode: string;
  available: boolean;
}

async function fetchBook(request: APIRequestContext, bookId: string): Promise<{
  availableCopies: number;
  totalCopies: number;
  copies: BookCopy[];
}> {
  const response = await request.get(`/api/catalog/books/${bookId}`);
  expect(response.ok(), await response.text()).toBe(true);
  return (await response.json()) as { availableCopies: number; totalCopies: number; copies: BookCopy[] };
}

async function borrowViaApi(
  request: APIRequestContext,
  token: string,
  bookId: string,
): Promise<{ id: string; dueAt: string }> {
  await pause();
  const response = await request.post('/api/circulation/loans', {
    headers: { Authorization: `Bearer ${token}` },
    data: { bookId },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()) as { id: string; dueAt: string };
}

async function returnAllActiveLoans(
  request: APIRequestContext,
  memberToken: string,
  bookId: string,
): Promise<void> {
  const response = await request.get('/api/circulation/loans', {
    headers: { Authorization: `Bearer ${memberToken}` },
  });
  if (!response.ok()) {
    return;
  }
  const loans = (await response.json()) as Array<{ id: string; bookId: string; status: string }>;
  for (const loan of loans) {
    if (loan.bookId === bookId && loan.status === 'ACTIVE') {
      await pause();
      await request.post(`/api/circulation/loans/${loan.id}/return`, {
        headers: { Authorization: `Bearer ${memberToken}` },
      });
    }
  }
}

async function awaitHoldReadyNotification(
  request: APIRequestContext,
  memberToken: string,
  bookId: string,
): Promise<void> {
  for (let attempt = 0; attempt < 25; attempt++) {
    await pause(600);
    const response = await request.get('/api/notifications/me', {
      headers: { Authorization: `Bearer ${memberToken}` },
    });
    if (!response.ok()) {
      continue;
    }
    const body = (await response.json()) as {
      notifications: Array<{ eventType: string; title: string; body: string }>;
    };
    if (
      body.notifications.some(
        (notification) =>
          notification.eventType === 'hold.ready' &&
          notification.title === 'Hold ready for pickup' &&
          notification.body.includes(bookId.slice(0, 8)),
      )
    ) {
      return;
    }
  }
  throw new Error(`Hold-ready notification for book ${bookId} was not delivered`);
}

test('member places a hold on an unavailable title, is notified when ready and collects it into a loan', async ({
  page,
  request,
}) => {
  const unique = Date.now();
  const title = `Hold Journey ${unique}`;
  const librarianToken = await passwordToken(request, 'librarian1', 'librarian-demo-pass');
  const memberToken = await passwordToken(request, 'member1', 'member-demo-pass');
  const bookId = await createBook(request, librarianToken, title);

  try {
    // Make two of the three copies unavailable, then borrow the last copy.
    const created = await fetchBook(request, bookId);
    expect(created.totalCopies).toBe(3);
    for (const copy of created.copies.slice(1)) {
      await pause();
      const updated = await request.put(`/api/catalog/books/${bookId}/copies/${copy.id}`, {
        headers: { Authorization: `Bearer ${librarianToken}` },
        data: { barcode: copy.barcode, available: false },
      });
      expect(updated.status(), await updated.text()).toBe(200);
    }
    expect((await fetchBook(request, bookId)).availableCopies).toBe(1);
    await borrowViaApi(request, memberToken, bookId);
    expect((await fetchBook(request, bookId)).availableCopies).toBe(0);

    await signIn(page, 'member1', 'member-demo-pass');

    await page.goto(`/books/${bookId}`);
    await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible();
    await expect(page.getByText('All 3 copies on loan')).toBeVisible();
    await page.getByTestId('place-hold-button').click();
    await expect(page.getByTestId('hold-status')).toContainText('Queue position 1');

    await page.getByRole('link', { name: 'Holds', exact: true }).click();
    await expect(page).toHaveURL(/\/holds$/);
    await expect(page.getByRole('heading', { level: 1, name: 'My holds' })).toBeVisible();
    const waitingRow = page.locator('[data-testid^="hold-row-"]', { hasText: title });
    await expect(waitingRow).toBeVisible();
    await expect(waitingRow.getByTestId(/^hold-status-/)).toHaveText('WAITING');
    await expect(waitingRow.getByTestId(/^hold-position-/)).toHaveText('Position 1');

    // Returning the borrowed copy promotes the hold to READY and notifies the member.
    await page.getByRole('link', { name: 'My loans', exact: true }).click();
    await expect(page).toHaveURL(/\/loans$/);
    const loanRow = page.locator('tr', { hasText: title });
    await loanRow.getByRole('button', { name: `Return ${title}` }).click();
    await expect(page.locator('tr', { hasText: title }).getByTestId(/^loan-status-/)).toHaveText('RETURNED');
    await awaitHoldReadyNotification(request, memberToken, bookId);

    await page.goto('/holds');
    const readyRow = page.locator('[data-testid^="hold-row-"]', { hasText: title });
    await expect(readyRow.getByTestId(/^hold-status-/)).toHaveText('READY');
    await expect(readyRow.getByTestId(/^hold-expires-/)).not.toHaveText('—');
    await readyRow.getByRole('button', { name: `Collect ${title}` }).click();
    await expect(page.getByTestId('hold-collect-status')).toContainText('Hold collected into a loan');
    await expect(readyRow.getByTestId(/^hold-status-/)).toHaveText('FULFILLED');

    await page.getByRole('link', { name: 'My loans', exact: true }).click();
    await expect(page.locator('tr', { hasText: title }).filter({ hasText: 'ACTIVE' })).toHaveCount(1);

    await page.getByRole('link', { name: 'Notifications', exact: true }).click();
    await expect(page.getByText('Hold ready for pickup').first()).toBeVisible();
  } finally {
    await returnAllActiveLoans(request, memberToken, bookId);
  }
});
