import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState, type ChangeEvent, type FormEvent } from 'react';
import { createBook, type CreateBookInput } from '../api';

const EMPTY_FORM: CreateBookInput = {
  title: '',
  author: '',
  isbn: '',
  subject: '',
  description: '',
};

export function CreateBookForm() {
  const queryClient = useQueryClient();
  const [form, setForm] = useState<CreateBookInput>(EMPTY_FORM);

  const mutation = useMutation({
    mutationFn: createBook,
    onSuccess: async () => {
      setForm(EMPTY_FORM);
      await queryClient.invalidateQueries({ queryKey: ['books'] });
    },
  });

  const update =
    (field: keyof CreateBookInput) =>
    (event: ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
      const value = event.target.value;
      setForm((current) => ({ ...current, [field]: value }));
    };

  const onSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    mutation.mutate(form);
  };

  return (
    <section className="create-book" aria-labelledby="create-book-heading">
      <h2 id="create-book-heading">Add a book</h2>
      <form onSubmit={onSubmit}>
        <div className="field">
          <label htmlFor="book-title">Title</label>
          <input id="book-title" name="title" value={form.title} onChange={update('title')} required />
        </div>
        <div className="field">
          <label htmlFor="book-author">Author</label>
          <input id="book-author" name="author" value={form.author} onChange={update('author')} required />
        </div>
        <div className="field">
          <label htmlFor="book-isbn">ISBN</label>
          <input id="book-isbn" name="isbn" value={form.isbn} onChange={update('isbn')} required />
        </div>
        <div className="field">
          <label htmlFor="book-subject">Subject</label>
          <input id="book-subject" name="subject" value={form.subject} onChange={update('subject')} required />
        </div>
        <div className="field field-wide">
          <label htmlFor="book-description">Description</label>
          <textarea
            id="book-description"
            name="description"
            rows={2}
            value={form.description ?? ''}
            onChange={update('description')}
          />
        </div>
        <div className="form-actions">
          <button type="submit" disabled={mutation.isPending}>
            {mutation.isPending ? 'Creating…' : 'Create book'}
          </button>
        </div>
      </form>
      {mutation.isError && (
        <p className="state error" role="alert">
          Could not create the book: {mutation.error.message}
        </p>
      )}
      {mutation.isSuccess && (
        <p className="state success" role="status">
          Book added to the catalog.
        </p>
      )}
    </section>
  );
}
