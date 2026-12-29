import { expect, test, type APIRequestContext } from '@playwright/test';

test.setTimeout(60_000);

function isbn13From(seed: string): string {
  const base = `978${seed.replace(/\D/g, '').padStart(9, '0').slice(-9)}`;
  let sum = 0;
  for (let i = 0; i < 12; i++) {
    sum += Number(base[i]) * (i % 2 === 0 ? 1 : 3);
  }
  const check = (10 - (sum % 10)) % 10;
  return `${base}${check}`;
}

interface SearchBody {
  query: string;
  hits: Array<{ id: string; title: string; author: string; subject: string }>;
}

async function searchHits(request: APIRequestContext, query: string): Promise<SearchBody['hits']> {
  const response = await request.get(`/api/search/books?q=${encodeURIComponent(query)}`);
  if (!response.ok()) {
    return [];
  }
  const body = (await response.json()) as SearchBody;
  return body.hits ?? [];
}

test('search catalog finds seeded books by title and author', async ({ page, request }) => {
  await expect
    .poll(async () => (await searchHits(request, 'Clean Code')).some((hit) => hit.title === 'Clean Code'), {
      timeout: 30_000,
      intervals: [1000],
    })
    .toBe(true);

  await page.goto('/');
  const searchBox = page.getByLabel('Search books');
  await searchBox.fill('Clean Code');

  const cleanCode = page.getByRole('link', { name: /Clean Code/ });
  await expect(cleanCode).toBeVisible();
  await expect(cleanCode).toContainText('Robert C. Martin');

  await searchBox.fill('Kleppmann');
  const ddia = page.getByRole('link', { name: /Designing Data-Intensive Applications/ });
  await expect(ddia).toBeVisible();
  await ddia.click();

  await expect(page).toHaveURL(/\/books\/33333333-3333-3333-3333-333333333333$/);
  await expect(
    page.getByRole('heading', { level: 1, name: 'Designing Data-Intensive Applications' }),
  ).toBeVisible();
});

test('newly created book becomes searchable after event lag', async ({ page, request }) => {
  const unique = Date.now();
  const title = `Searchable Arrival ${unique}`;
  const author = `Lag Author ${unique}`;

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
      author,
      isbn: isbn13From(String(unique)),
      subject: 'Search Journey',
      description: 'Created to prove event-driven search indexing',
    },
  });
  expect(created.status()).toBe(201);
  const book = (await created.json()) as { id: string };

  await expect
    .poll(async () => (await searchHits(request, title)).some((hit) => hit.id === book.id), {
      timeout: 45_000,
      intervals: [1000],
    })
    .toBe(true);

  await page.goto('/');
  await page.getByLabel('Search books').fill(title);
  const result = page.getByRole('link', { name: new RegExp(title) });
  await expect(result).toBeVisible();
  await expect(result).toContainText(author);
  await result.click();

  await expect(page).toHaveURL(new RegExp(`/books/${book.id}$`));
  await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible();
  await expect(page.getByText('3 of 3 copies available')).toBeVisible();
});
