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
      author: 'Fines Author',
      isbn: isbn13From(String(Date.now())),
      subject: 'Fines',
      description: 'Created for the fines failure-path journey',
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
  // the idempotent accrual trigger a few times so event lag does not race.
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

async function activeLoansForBook(
  request: APIRequestContext,
  memberToken: string,
  bookId: string,
): Promise<Array<{ id: string; status: string; bookId: string }>> {
  await pause();
  const response = await request.get('/api/circulation/loans', {
    headers: { Authorization: `Bearer ${memberToken}` },
  });
  expect(response.ok()).toBe(true);
  const loans = (await response.json()) as Array<{ id: string; status: string; bookId: string }>;
  return loans.filter((loan) => loan.bookId === bookId && loan.status === 'ACTIVE');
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

async function returnAllActiveLoans(
  request: APIRequestContext,
  memberToken: string,
  bookId?: string,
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
    if (loan.status !== 'ACTIVE') {
      continue;
    }
    if (bookId && loan.bookId !== bookId) {
      continue;
    }
    await postWithRetry(request, `/api/circulation/loans/${loan.id}/return`, memberToken);
  }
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

test('member sees an overdue fine, is blocked from borrowing with compensation, pays and borrows again', async ({
  page,
  request,
}) => {
  const unique = Date.now();
  const title = `Fines Journey ${unique}`;
  const librarianToken = await passwordToken(request, 'librarian1', 'librarian-demo-pass');
  const memberToken = await passwordToken(request, 'member1', 'member-demo-pass');
  const bookId = await createBook(request, librarianToken, title);

  try {
    const loan = await borrowViaApi(request, memberToken, bookId);
    const asOf = new Date(new Date(loan.dueAt).getTime() + 3 * 24 * 60 * 60 * 1000).toISOString();
    await runAccrualUntilTracked(request, librarianToken, asOf);

    await signIn(page, 'member1', 'member-demo-pass');

    await page.getByRole('link', { name: 'Fines', exact: true }).click();
    await expect(page).toHaveURL(/\/fines$/);
    await expect(page.getByRole('heading', { level: 1, name: 'Your fines' })).toBeVisible();
    await expect(page.getByTestId('fines-total')).toContainText('₹15');
    const fineRow = page.locator('tr', { hasText: loan.id.slice(0, 8) });
    await expect(fineRow).toBeVisible();
    await expect(fineRow.getByTestId(/^fine-days-/)).toHaveText('3');
    await expect(fineRow.getByTestId(/^fine-outstanding-/)).toHaveText('₹15');
    await expect(fineRow.getByTestId(/^fine-status-/)).toHaveText('UNPAID');

    // Borrow attempt is refused with a clear reason and stock is unchanged (saga compensated).
    await page.goto(`/books/${bookId}`);
    await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible();
    await expect(page.getByText('2 of 3 copies available')).toBeVisible();
    await page.getByTestId('borrow-button').click();
    await expect(page.getByTestId('borrow-error')).toContainText('unpaid fines of ₹15');
    await expect(page.getByText('2 of 3 copies available')).toBeVisible();
    const activeAfterRefusal = await activeLoansForBook(request, memberToken, bookId);
    expect(activeAfterRefusal).toHaveLength(1);

    // Pay the fine on the Fines page; balance clears.
    await page.getByRole('link', { name: 'Fines', exact: true }).click();
    await expect(page).toHaveURL(/\/fines$/);
    await expect(fineRow.getByTestId(/^fine-pay-/)).toBeVisible();
    await fineRow.getByTestId(/^fine-pay-/).click();
    await expect(page.getByTestId('fines-status')).toContainText('Fine paid');
    await expect(page.getByTestId('fines-total')).toContainText('₹0');
    await expect(fineRow.getByTestId(/^fine-status-/)).toHaveText('PAID');
    await expect(fineRow.getByTestId(/^fine-pay-/)).toHaveCount(0);

    // Now borrowing succeeds.
    await page.goto(`/books/${bookId}`);
    await expect(page.getByText('2 of 3 copies available')).toBeVisible();
    await page.getByTestId('borrow-button').click();
    await expect(page.getByTestId('borrow-status')).toContainText('Book borrowed');
    await expect(page.getByText('1 of 3 copies available')).toBeVisible();
  } finally {
    await payAllUnpaidFines(request, memberToken);
    await returnAllActiveLoans(request, memberToken, bookId);
  }
});

test('unpaid balance above ₹200 marks the member DELINQUENT and blocks borrowing until reactivated', async ({
  page,
  request,
}) => {
  const unique = Date.now() + 1;
  const title = `Delinquent Journey ${unique}`;
  const librarianToken = await passwordToken(request, 'librarian1', 'librarian-demo-pass');
  const memberToken = await passwordToken(request, 'member1', 'member-demo-pass');
  const bookId = await createBook(request, librarianToken, title);

  try {
    const loan = await borrowViaApi(request, memberToken, bookId);
    const asOf = new Date(new Date(loan.dueAt).getTime() + 41 * 24 * 60 * 60 * 1000).toISOString();
    await runAccrualUntilTracked(request, librarianToken, asOf);

    await pause();
    const profileResponse = await request.get('/api/members/me', {
      headers: { Authorization: `Bearer ${memberToken}` },
    });
    expect(profileResponse.ok()).toBe(true);
    const profile = (await profileResponse.json()) as { id: string; status: string };
    expect(profile.status).toBe('DELINQUENT');

    await signIn(page, 'member1', 'member-demo-pass');
    await page.getByRole('link', { name: 'Profile', exact: true }).click();
    await expect(page).toHaveURL(/\/profile$/);
    await expect(page.getByTestId('profile-status')).toHaveText('DELINQUENT');

    await page.getByRole('link', { name: 'Fines', exact: true }).click();
    await expect(page).toHaveURL(/\/fines$/);
    await expect(page.getByTestId('fines-total')).toContainText('₹205');
    await expect(page.getByTestId('fines-delinquent-notice')).toBeVisible();

    await page.goto(`/books/${bookId}`);
    await expect(page.getByText('2 of 3 copies available')).toBeVisible();
    await page.getByTestId('borrow-button').click();
    await expect(page.getByTestId('borrow-error')).toContainText('DELINQUENT');
    await expect(page.getByText('2 of 3 copies available')).toBeVisible();
    const activeAfterRefusal = await activeLoansForBook(request, memberToken, bookId);
    expect(activeAfterRefusal).toHaveLength(1);
  } finally {
    await payAllUnpaidFines(request, memberToken);
    await pause();
    const memberId = await profileIdFromRequest(request, memberToken);
    if (memberId) {
      await postWithRetry(request, `/api/members/${memberId}/reactivate`, librarianToken);
    }
    await returnAllActiveLoans(request, memberToken, bookId);
  }
});

async function profileIdFromRequest(request: APIRequestContext, memberToken: string): Promise<string> {
  let id = '';
  for (let attempt = 0; attempt < 3; attempt++) {
    await pause(400);
    const response = await request.get('/api/members/me', {
      headers: { Authorization: `Bearer ${memberToken}` },
    });
    if (response.ok()) {
      id = ((await response.json()) as { id: string }).id;
      break;
    }
  }
  return id;
}
