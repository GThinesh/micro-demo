import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState, type ChangeEvent, type FormEvent } from 'react';
import {
  addCopy,
  updateBook,
  updateCopy,
  uploadCover,
  uploadEbook,
  type CreateBookInput,
} from '../api';
import type { BookDetail, Copy } from '../types';

function CopyRow({ bookId, copy }: { bookId: string; copy: Copy }) {
  const queryClient = useQueryClient();
  const [barcode, setBarcode] = useState(copy.barcode);
  const [available, setAvailable] = useState(copy.available);

  const mutation = useMutation({
    mutationFn: () => updateCopy(bookId, copy.id, { barcode: barcode.trim(), available }),
    onSuccess: async () => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['book', bookId] }),
        queryClient.invalidateQueries({ queryKey: ['books'] }),
      ]);
    },
  });

  return (
    <li className="copy-row" data-testid={`copy-row-${copy.barcode}`}>
      <div className="copy-fields">
        <input
          aria-label={`Barcode for copy ${copy.barcode}`}
          value={barcode}
          onChange={(event) => setBarcode(event.target.value)}
          required
        />
        <label className="copy-available">
          <input
            type="checkbox"
            checked={available}
            aria-label={`Available for copy ${copy.barcode}`}
            onChange={(event) => setAvailable(event.target.checked)}
          />
          Available
        </label>
        <button type="button" onClick={() => mutation.mutate()} disabled={mutation.isPending}>
          {mutation.isPending ? 'Saving…' : 'Save copy'}
        </button>
      </div>
      {mutation.isError && (
        <p className="state error" role="alert">
          Could not update copy: {mutation.error.message}
        </p>
      )}
    </li>
  );
}

interface EditBookPanelProps {
  book: BookDetail;
}

export function EditBookPanel({ book }: EditBookPanelProps) {
  const queryClient = useQueryClient();
  const [form, setForm] = useState<CreateBookInput>({
    title: book.title,
    author: book.author,
    isbn: book.isbn,
    subject: book.subject,
    description: book.description ?? '',
  });
  const [newBarcode, setNewBarcode] = useState('');
  const [coverFile, setCoverFile] = useState<File | null>(null);
  const [ebookFile, setEbookFile] = useState<File | null>(null);
  const [coverInputKey, setCoverInputKey] = useState(0);
  const [ebookInputKey, setEbookInputKey] = useState(0);

  useEffect(() => {
    setForm({
      title: book.title,
      author: book.author,
      isbn: book.isbn,
      subject: book.subject,
      description: book.description ?? '',
    });
    setNewBarcode('');
  }, [book.id]);

  const refreshBook = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: ['book', book.id] }),
      queryClient.invalidateQueries({ queryKey: ['books'] }),
    ]);
  };

  const saveBook = useMutation({
    mutationFn: () => updateBook(book.id, form),
    onSuccess: refreshBook,
  });

  const addCopyMutation = useMutation({
    mutationFn: () => addCopy(book.id, newBarcode.trim()),
    onSuccess: async () => {
      setNewBarcode('');
      await refreshBook();
    },
  });

  const coverMutation = useMutation({
    mutationFn: (file: File) => uploadCover(book.id, file),
    onSuccess: async () => {
      setCoverFile(null);
      setCoverInputKey((key) => key + 1);
      await refreshBook();
    },
  });

  const ebookMutation = useMutation({
    mutationFn: (file: File) => uploadEbook(book.id, file),
    onSuccess: async () => {
      setEbookFile(null);
      setEbookInputKey((key) => key + 1);
      await refreshBook();
    },
  });

  const updateField =
    (field: keyof CreateBookInput) =>
    (event: ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
      const value = event.target.value;
      setForm((current) => ({ ...current, [field]: value }));
    };

  const onSubmitBook = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    saveBook.mutate();
  };

  const onAddCopy = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (newBarcode.trim().length > 0) {
      addCopyMutation.mutate();
    }
  };

  return (
    <section className="edit-book" aria-labelledby="edit-book-heading">
      <h2 id="edit-book-heading">Manage this book</h2>

      <form onSubmit={onSubmitBook} aria-label="Edit book">
        <div className="field">
          <label htmlFor="edit-book-title">Title</label>
          <input id="edit-book-title" value={form.title} onChange={updateField('title')} required />
        </div>
        <div className="field">
          <label htmlFor="edit-book-author">Author</label>
          <input id="edit-book-author" value={form.author} onChange={updateField('author')} required />
        </div>
        <div className="field">
          <label htmlFor="edit-book-isbn">ISBN</label>
          <input id="edit-book-isbn" value={form.isbn} onChange={updateField('isbn')} required />
        </div>
        <div className="field">
          <label htmlFor="edit-book-subject">Subject</label>
          <input id="edit-book-subject" value={form.subject} onChange={updateField('subject')} required />
        </div>
        <div className="field field-wide">
          <label htmlFor="edit-book-description">Description</label>
          <textarea
            id="edit-book-description"
            rows={2}
            value={form.description ?? ''}
            onChange={updateField('description')}
          />
        </div>
        <div className="form-actions">
          <button type="submit" disabled={saveBook.isPending}>
            {saveBook.isPending ? 'Saving…' : 'Save book'}
          </button>
        </div>
      </form>
      {saveBook.isError && (
        <p className="state error" role="alert">
          Could not save the book: {saveBook.error.message}
        </p>
      )}
      {saveBook.isSuccess && (
        <p className="state success" role="status">
          Book updated.
        </p>
      )}

      <div className="manage-media">
        <div className="media-form">
          <h3>Cover image</h3>
          <label htmlFor="cover-upload">Cover image</label>
          <input
            key={coverInputKey}
            id="cover-upload"
            type="file"
            accept="image/png,image/jpeg,image/webp"
            onChange={(event) => setCoverFile(event.target.files?.[0] ?? null)}
          />
          <button
            type="button"
            disabled={!coverFile || coverMutation.isPending}
            onClick={() => coverFile && coverMutation.mutate(coverFile)}
          >
            {coverMutation.isPending ? 'Uploading…' : 'Upload cover'}
          </button>
          {coverMutation.isError && (
            <p className="state error" role="alert">
              Could not upload cover: {coverMutation.error.message}
            </p>
          )}
          {coverMutation.isSuccess && (
            <p className="state success" role="status">
              Cover uploaded.
            </p>
          )}
        </div>

        <div className="media-form">
          <h3>E-book file</h3>
          <label htmlFor="ebook-upload">E-book file</label>
          <input
            key={ebookInputKey}
            id="ebook-upload"
            type="file"
            accept="application/pdf,application/epub+zip"
            onChange={(event) => setEbookFile(event.target.files?.[0] ?? null)}
          />
          <button
            type="button"
            disabled={!ebookFile || ebookMutation.isPending}
            onClick={() => ebookFile && ebookMutation.mutate(ebookFile)}
          >
            {ebookMutation.isPending ? 'Uploading…' : 'Upload e-book'}
          </button>
          {ebookMutation.isError && (
            <p className="state error" role="alert">
              Could not upload e-book: {ebookMutation.error.message}
            </p>
          )}
          {ebookMutation.isSuccess && (
            <p className="state success" role="status">
              E-book uploaded.
            </p>
          )}
        </div>
      </div>

      <section className="manage-copies" aria-labelledby="manage-copies-heading">
        <h3 id="manage-copies-heading">Copies</h3>
        <ul className="copy-edit-list">
          {book.copies.map((copy) => (
            <CopyRow key={`${copy.id}-${copy.barcode}-${copy.available}`} bookId={book.id} copy={copy} />
          ))}
        </ul>
        <form className="add-copy-form" onSubmit={onAddCopy}>
          <div className="field">
            <label htmlFor="new-copy-barcode">New copy barcode</label>
            <input
              id="new-copy-barcode"
              value={newBarcode}
              onChange={(event) => setNewBarcode(event.target.value)}
              required
            />
          </div>
          <button type="submit" disabled={addCopyMutation.isPending}>
            {addCopyMutation.isPending ? 'Adding…' : 'Add copy'}
          </button>
        </form>
        {addCopyMutation.isError && (
          <p className="state error" role="alert">
            Could not add copy: {addCopyMutation.error.message}
          </p>
        )}
        {addCopyMutation.isSuccess && (
          <p className="state success" role="status">
            Copy added.
          </p>
        )}
      </section>
    </section>
  );
}
