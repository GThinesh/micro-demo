import type { BookDetail, BookSummary } from './types';

const BASE = '/api/catalog';

async function getJson<T>(path: string): Promise<T> {
  const response = await fetch(`${BASE}${path}`);
  if (!response.ok) {
    throw new Error(`Request failed with HTTP ${response.status}`);
  }
  return response.json() as Promise<T>;
}

export function fetchBooks(): Promise<BookSummary[]> {
  return getJson<BookSummary[]>('/books');
}

export function fetchBook(id: string): Promise<BookDetail> {
  return getJson<BookDetail>(`/books/${encodeURIComponent(id)}`);
}
