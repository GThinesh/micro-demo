import { accessToken } from './auth';
import type { BookDetail, BookSummary, Member, SearchResponse } from './types';

const BASE = '/api/catalog';
const SEARCH_BASE = '/api/search';
const MEMBERS_BASE = '/api/members';

async function getJson<T>(url: string): Promise<T> {
  const response = await fetch(url);
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<T>;
}

async function errorMessage(response: Response): Promise<string> {
  try {
    const body = (await response.json()) as {
      detail?: string;
      message?: string;
      errors?: Record<string, string>;
    };
    if (body.errors && Object.keys(body.errors).length > 0) {
      return Object.entries(body.errors)
        .map(([field, message]) => `${field}: ${message}`)
        .join('; ');
    }
    if (body.detail) {
      return body.detail;
    }
    if (body.message) {
      return body.message;
    }
  } catch {
    // Fall through to the generic status message when the body is not JSON.
  }
  return `Request failed with HTTP ${response.status}`;
}

async function authorizationHeader(): Promise<Record<string, string>> {
  const token = await accessToken();
  return token ? { Authorization: `Bearer ${token}` } : {};
}

export function fetchBooks(): Promise<BookSummary[]> {
  return getJson<BookSummary[]>(`${BASE}/books`);
}

export function fetchBook(id: string): Promise<BookDetail> {
  return getJson<BookDetail>(`${BASE}/books/${encodeURIComponent(id)}`);
}

export function searchBooks(query: string): Promise<SearchResponse> {
  return getJson<SearchResponse>(`${SEARCH_BASE}/books?q=${encodeURIComponent(query)}`);
}

export interface CreateBookInput {
  title: string;
  author: string;
  isbn: string;
  subject: string;
  description?: string;
}

export async function createBook(input: CreateBookInput): Promise<BookDetail> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(`${BASE}/books`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...authHeaders,
    },
    body: JSON.stringify(input),
  });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<BookDetail>;
}

async function authGetJson<T>(url: string): Promise<T> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(url, { headers: authHeaders });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<T>;
}

async function postMemberAction(url: string): Promise<Member> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(url, { method: 'POST', headers: authHeaders });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<Member>;
}

export function fetchMyProfile(): Promise<Member> {
  return authGetJson<Member>(`${MEMBERS_BASE}/me`);
}

export function fetchMembers(): Promise<Member[]> {
  return authGetJson<Member[]>(MEMBERS_BASE);
}

export function suspendMember(id: string): Promise<Member> {
  return postMemberAction(`${MEMBERS_BASE}/${encodeURIComponent(id)}/suspend`);
}

export function reactivateMember(id: string): Promise<Member> {
  return postMemberAction(`${MEMBERS_BASE}/${encodeURIComponent(id)}/reactivate`);
}
