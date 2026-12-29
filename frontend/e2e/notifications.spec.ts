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
      author: 'Notifications Author',
      isbn: isbn13From(String(Date.now())),
      subject: 'Notifications',
      description: 'Created for the notifications choreography journey',
    },
  });
  expect(created.status(), await created.text()).toBe(201);
  return ((await created.json()) as { id: string }).id;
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

async function runAccrualUntilTracked(
  request: APIRequestContext,
  librarianToken: string,
  asOf: string,
): Promise<void> {
  // The loan must first be consumed from circulation.events into Fines; poll
  // the idempotent accrual trigger so event lag does not race.
  for (let attempt = 0; attempt < 8; attempt++) {
    await pause(1000);
    const response = await request.post(
      `/api/fines/accrual/run?asOf=${encodeURIComponent(asOf)}`,
      { headers: { Authorization: `Bearer ${librarianToken}` } },
    );
    expect(response.status(), await response.text()).toBe(200);
    const body = (await response.json()) as { finesAccrued: number };
    if (body.finesAccrued > 0) {
      return;
    }
  }
  throw new Error(`Loan was not accrued by Fines as of ${asOf}`);
}

interface InboxNotification {
  id: string;
  eventType: string;
  title: string;
  body: string;
  emailStatus: string;
  unread: boolean;
}

async function awaitInboxNotification(
  request: APIRequestContext,
  memberToken: string,
  predicate: (notification: InboxNotification) => boolean,
  description: string,
): Promise<void> {
  for (let attempt = 0; attempt < 20; attempt++) {
    await pause(700);
    const response = await request.get('/api/notifications/me', {
      headers: { Authorization: `Bearer ${memberToken}` },
    });
    if (!response.ok()) {
      continue;
    }
    const body = (await response.json()) as { notifications: InboxNotification[] };
    if (body.notifications.some(predicate)) {
      return;
    }
  }
  throw new Error(`Notification was not observed: ${description}`);
}

async function mailpitText(request: APIRequestContext, id: string): Promise<string> {
  await pause();
  const detail = await request.get(`/mailpit/api/v1/message/${encodeURIComponent(id)}`);
  if (!detail.ok()) {
    return '';
  }
  const body = (await detail.json()) as Record<string, unknown>;
  const text = body.Text ?? body.text ?? body.HTML ?? body.html;
  return typeof text === 'string' ? text : '';
}

async function awaitMailpitEmail(
  request: APIRequestContext,
  subject: string,
  recipient: string,
  marker: string,
): Promise<void> {
  for (let attempt = 0; attempt < 12; attempt++) {
    await pause(700);
    const response = await request.get(
      `/mailpit/api/v1/search?query=${encodeURIComponent(`to:"${recipient}"`)}&limit=100`,
    );
    if (!response.ok()) {
      continue;
    }
    const body = (await response.json()) as {
      messages?: Array<{ ID?: string; id?: string; Subject?: string; subject?: string }>;
    };
    for (const message of body.messages ?? []) {
      const messageSubject = message.Subject ?? message.subject;
      const id = message.ID ?? message.id;
      if (messageSubject !== subject || !id) {
        continue;
      }
      const text = await mailpitText(request, id);
      if (text.includes(marker)) {
        return;
      }
    }
  }
  throw new Error(`Mailpit email "${subject}" to ${recipient} containing ${marker} was not observed`);
}

async function postWithRetry(
  request: APIRequestContext,
  url: string,
  token: string,
): Promise<boolean> {
  for (let attempt = 0; attempt < 3; attempt++) {
    await pause(400);
    const response = await request.post(url, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (response.ok()) {
      return true;
    }
  }
  return false;
}

async function payAllUnpaidFines(request: APIRequestContext, memberToken: string): Promise<void> {
  await pause();
  const response = await request.get('/api/fines/me', {
    headers: { Authorization: `Bearer ${memberToken}` },
  });
  if (!response.ok()) {
    return;
  }
  const body = (await response.json()) as {
    fines: Array<{ id: string; status: string; outstanding: number }>;
  };
  for (const fine of body.fines) {
    if (fine.status === 'UNPAID' && fine.outstanding > 0) {
      await postWithRetry(request, `/api/fines/${fine.id}/pay`, memberToken);
    }
  }
}

async function returnAllActiveLoans(
  request: APIRequestContext,
  memberToken: string,
  bookId: string,
): Promise<void> {
  await pause();
  const response = await request.get('/api/circulation/loans', {
    headers: { Authorization: `Bearer ${memberToken}` },
  });
  if (!response.ok()) {
    return;
  }
  const loans = (await response.json()) as Array<{ id: string; status: string; bookId: string }>;
  for (const loan of loans) {
    if (loan.status === 'ACTIVE' && loan.bookId === bookId) {
      await postWithRetry(request, `/api/circulation/loans/${loan.id}/return`, memberToken);
    }
  }
}

test('return and overdue fine accrual produce member notifications and a Mailpit email (choreography)', async ({
  page,
  request,
}) => {
  const unique = Date.now();
  const title = `Notifications Journey ${unique}`;
  const librarianToken = await passwordToken(request, 'librarian1', 'librarian-demo-pass');
  const memberToken = await passwordToken(request, 'member1', 'member-demo-pass');
  const bookId = await createBook(request, librarianToken, title);

  try {
    const loan = await borrowViaApi(request, memberToken, bookId);
    const loanMarker = loan.id.slice(0, 8);
    const asOf = new Date(new Date(loan.dueAt).getTime() + 3 * 24 * 60 * 60 * 1000).toISOString();
    await runAccrualUntilTracked(request, librarianToken, asOf);

    // Fine accrual emits fine.accrued -> Notifications records and emails it.
    await awaitInboxNotification(
      request,
      memberToken,
      (n) => n.eventType === 'fine.accrued' && n.body.includes(loanMarker) && n.body.includes('₹15')
        && n.emailStatus === 'SENT',
      `fine.accrued for loan ${loan.id}`,
    );

    await signIn(page, 'member1', 'member-demo-pass');
    await page.getByRole('link', { name: 'My loans' }).click();
    await expect(page).toHaveURL(/\/loans$/);
    const loanRow = page.locator('tr', { hasText: title });
    await expect(loanRow).toBeVisible();
    await loanRow.getByRole('button', { name: `Return ${title}` }).click();
    await expect(page.locator('tr', { hasText: title }).getByTestId(/^loan-status-/)).toHaveText('RETURNED');

    // Returning emits loan.returned -> Notifications records and emails it.
    await awaitInboxNotification(
      request,
      memberToken,
      (n) => n.eventType === 'loan.returned' && n.body.includes(loanMarker),
      `loan.returned for loan ${loan.id}`,
    );

    // The SPA inbox shows both notifications, newest first, with unread styling.
    await page.getByRole('link', { name: 'Notifications', exact: true }).click();
    await expect(page).toHaveURL(/\/notifications$/);
    await expect(page.getByRole('heading', { level: 1, name: 'Your notifications' })).toBeVisible();
    await expect(page.getByTestId('notifications-list')).toBeVisible();

    const fineNotification = page
      .locator('li.notification-item', { hasText: loanMarker })
      .filter({ hasText: 'Overdue fine accrued' });
    await expect(fineNotification).toHaveCount(1);
    await expect(fineNotification).toContainText('₹15');
    await expect(fineNotification).toContainText('Fine accrued');
    await expect(fineNotification).toContainText('Email: SENT');
    await expect(fineNotification).toHaveAttribute('data-unread', 'true');

    const returnedNotification = page
      .locator('li.notification-item', { hasText: loanMarker })
      .filter({ hasText: 'Book returned' });
    await expect(returnedNotification).toHaveCount(1);
    await expect(returnedNotification).toContainText('Returned');

    // Mark all read updates the inbox state.
    await page.getByTestId('notifications-mark-all').click();
    await expect(page.getByTestId('notifications-unread-count')).toHaveText('Unread: 0');
    await expect(page.getByTestId('notifications-mark-all')).toBeDisabled();

    // The choreography email is visible through Mailpit (API is exposed via Kong).
    await awaitMailpitEmail(request, 'Overdue fine accrued', 'member1@library.test', loanMarker);
  } finally {
    await payAllUnpaidFines(request, memberToken);
    await returnAllActiveLoans(request, memberToken, bookId);
  }
});
