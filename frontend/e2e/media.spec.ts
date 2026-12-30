import { expect, test, type Page } from '@playwright/test';

test.setTimeout(90_000);

const COVER_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAADwAAABaCAIAAABrM6JiAAAAb0lEQVR4nO3OQQ3AMAwAsSAagTEs6nLYJzfJkgF4zvv8zqwPpMOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA2Z98CF9ARrhBvU7LEjlAAAAAElFTkSuQmCC',
  'base64',
);

const EBOOK_PDF = Buffer.from(
  'JVBERi0xLjQKMSAwIG9iajw8L1R5cGUvQ2F0YWxvZy9QYWdlcyAyIDAgUj4+ZW5kb2JqCjIgMCBvYmo8PC9UeXBlL1BhZ2VzL0tpZHNbMyAwIFJdL0NvdW50IDE+PmVuZG9iagozIDAgb2JqPDwvVHlwZS9QYWdlL1BhcmVudCAyIDAgUi9NZWRpYUJveFswIDAgMjAwIDIwMF0+PmVuZG9iagp0cmFpbGVyPDwvUm9vdCAxIDAgUj4+CiUlRU9GCg==',
  'base64',
);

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

test('librarian manages a book with cover and e-book; member sees the cover', async ({ page, request }) => {
  const unique = `${Date.now()}`.slice(-7);
  const title = `Media Journey ${unique}`;
  const editedTitle = `Media Journey Edited ${unique}`;
  const isbn = isbn13From(unique);
  const barcode = `MEDIA-${unique}`;

  await signIn(page, 'librarian1', 'librarian-demo-pass');
  await expect(page.getByTestId('auth-user')).toHaveText('librarian1');

  await page.getByLabel('Title').fill(title);
  await page.getByLabel('Author').fill('Media Author');
  await page.getByLabel('ISBN').fill(isbn);
  await page.getByLabel('Subject').fill('Media Science');
  await page.getByLabel('Description').fill('Created for the media journey');
  await page.getByRole('button', { name: 'Create book' }).click();
  await expect(page.getByRole('status')).toContainText('Book added to the catalog');

  await page.getByRole('link', { name: new RegExp(title) }).click();
  await expect(page).toHaveURL(/\/books\/[0-9a-f-]+$/);
  const bookId = page.url().split('/').pop()!;
  const bookPath = `/api/bff/catalog/books/${bookId}`;

  // Edit the book.
  await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible();
  await page.getByLabel('Title').fill(editedTitle);
  await page.getByLabel('Author').fill('Ada Editor');
  await page.getByLabel('Subject').fill('Media Science Edited');
  await page.getByLabel('Description').fill('Edited through the librarian panel');
  await page.getByRole('button', { name: 'Save book' }).click();
  await expect(page.getByRole('status')).toContainText('Book updated');
  await expect(page.getByRole('heading', { level: 1, name: editedTitle })).toBeVisible();

  // Add a copy and toggle its availability.
  await page.getByLabel('New copy barcode').fill(barcode);
  await page.getByRole('button', { name: 'Add copy' }).click();
  const copyRow = page.getByTestId(`copy-row-${barcode}`);
  await expect(copyRow).toBeVisible();
  await copyRow.getByLabel(`Available for copy ${barcode}`).uncheck();
  await copyRow.getByRole('button', { name: 'Save copy' }).click();
  await expect(page.getByTestId(`copy-${barcode}`)).toContainText('On loan');

  // Upload a cover image and an e-book file through the UI.
  await page.getByLabel('Cover image').setInputFiles({
    name: 'cover.png',
    mimeType: 'image/png',
    buffer: COVER_PNG,
  });
  await page.getByRole('button', { name: 'Upload cover' }).click();
  await expect(page.getByText('Cover uploaded.')).toBeVisible();
  const cover = page.getByTestId('book-cover');
  await expect(cover).toBeVisible();
  await expect(cover).toHaveAttribute('src', `${bookPath}/cover`);
  await expect.poll(() => cover.evaluate((img: HTMLImageElement) => img.naturalWidth)).toBeGreaterThan(0);

  await page.getByLabel('E-book file').setInputFiles({
    name: 'ebook.pdf',
    mimeType: 'application/pdf',
    buffer: EBOOK_PDF,
  });
  await page.getByRole('button', { name: 'Upload e-book' }).click();
  await expect(page.getByText('E-book uploaded.')).toBeVisible();
  await expect(page.getByTestId('ebook-link')).toHaveAttribute('href', `${bookPath}/ebook`);

  // Sign out to view the page as an anonymous visitor.
  await page.getByRole('button', { name: 'Sign out' }).click();
  const confirmLogout = page.locator('#kc-logout');
  if (await confirmLogout.isVisible().catch(() => false)) {
    await confirmLogout.click();
  }
  await expect(page.getByRole('button', { name: 'Sign in' })).toBeVisible();

  // The catalog grid loads cover thumbnails in parallel; let the per-second
  // Kong rate-limit window reset before requesting this book's detail and cover.
  await page.waitForTimeout(1200);
  await page.goto(`/books/${bookId}`);
  await expect(page.getByRole('heading', { level: 1, name: editedTitle })).toBeVisible();
  await expect(page.getByText('Manage this book')).toHaveCount(0);
  const anonymousCover = page.getByTestId('book-cover');
  await expect(anonymousCover).toBeVisible();
  await expect(anonymousCover).toHaveAttribute('src', `${bookPath}/cover`);
  await expect
    .poll(() => anonymousCover.evaluate((img: HTMLImageElement) => img.naturalWidth))
    .toBeGreaterThan(0);
  await expect(page.getByTestId('ebook-link')).toBeVisible();

  const ebookResponse = await request.get(`${bookPath}/ebook`);
  expect(ebookResponse.status()).toBe(200);
  expect(ebookResponse.headers()['content-type']).toContain('application/pdf');
  expect(Buffer.from(await ebookResponse.body())).toEqual(EBOOK_PDF);

  // A signed-in member sees the cover and e-book link but no management panel.
  await signIn(page, 'member1', 'member-demo-pass');
  await expect(page.getByTestId('auth-role')).toHaveText('member');
  await page.goto(`/books/${bookId}`);
  await expect(page.getByRole('heading', { level: 1, name: editedTitle })).toBeVisible();
  await expect(page.getByText('Manage this book')).toHaveCount(0);
  const memberCover = page.getByTestId('book-cover');
  await expect(memberCover).toBeVisible();
  await expect
    .poll(() => memberCover.evaluate((img: HTMLImageElement) => img.naturalWidth))
    .toBeGreaterThan(0);
  await expect(page.getByTestId('ebook-link')).toBeVisible();
});
