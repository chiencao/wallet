// nexxo-fp: c291d2d8
/** Phase 0 placeholder: the frontend agent replaces each page (docs/design.md §8). */
export function Placeholder({ title }: { title: string }) {
  return (
    <main className="mx-auto max-w-3xl p-8">
      <h1 className="text-2xl font-semibold">{title}</h1>
      <p className="mt-2 text-slate-500">Coming soon.</p>
    </main>
  )
}
