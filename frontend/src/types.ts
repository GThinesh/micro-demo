export interface BookSummary {
  id: string;
  title: string;
  author: string;
  isbn: string;
  subject: string;
  coverUrl?: string | null;
  ebookUrl?: string | null;
  totalCopies: number;
  availableCopies: number;
}

export interface Copy {
  id: string;
  barcode: string;
  available: boolean;
}

export interface SearchResponse {
  query: string;
  hits: BookSummary[];
  estimatedTotalHits: number;
  limit: number;
}

export interface BookDetail extends BookSummary {
  description: string | null;
  copies: Copy[];
  createdAt: string;
  updatedAt: string;
}

export type MemberStatus = 'ACTIVE' | 'SUSPENDED' | 'DELINQUENT';

export interface Member {
  id: string;
  username: string;
  displayName: string;
  status: MemberStatus;
  email: string;
  phone: string;
  address: string;
  createdAt: string;
  updatedAt: string;
}
