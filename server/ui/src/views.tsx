// Extension views (docs/extensions.md, "Cache and history"): what the server
// keeps of each extension per profile, as read-only tables. The sidebar lists
// Extensions > {extension · view} > profiles; nothing here calls an extension.
import { DetailsTable, LumenLayout, SidebarSection } from '@columenlabs/lumen-ui';
import { Badge } from '@columenlabs/lumen-ui/ui/badge';
import { useQuery } from '@tanstack/react-query';
import { useParams } from '@tanstack/react-router';
import { Tabs, TabsList, TabsTrigger } from '@columenlabs/lumen-ui/ui/tabs';
import { useState } from 'react';
import { ListIcon } from 'lucide-react';
import { ago, api } from './api';

type ViewDecl = { id: string; title: string; row?: string; history?: boolean };
type ViewList = { extension: string; name: string; views: ViewDecl[]; profiles: string[] };
type ViewRow = {
  id: string;
  title?: string;
  type?: string;
  show?: string;
  season?: number;
  episode?: number;
  poster?: string;
  progress?: number;
  resume_ms?: number;
  length_ms?: number;
  watched?: boolean;
  updated?: string;
};
type ViewPage = { view: ViewDecl; profile: string; kept_at?: string; old?: boolean; items: ViewRow[] };

const useViews = () =>
  useQuery({ queryKey: ['ext-views'], queryFn: () => api<{ extensions: ViewList[] }>('/admin/extensions/views').then((r) => r.extensions), refetchInterval: 60_000 });

const path = (ext: string, profile: string) => `/ui/ext/${encodeURIComponent(ext)}/${encodeURIComponent(profile)}`;

/** The sidebar's Extensions section: one item per extension, its profiles under it; hidden when none names views. */
export function ExtensionNav() {
  const q = useViews();
  const items = (q.data ?? []).map((e) => ({
    id: e.extension,
    title: e.name,
    to: path(e.extension, e.profiles[0] ?? '-'),
    icon: ListIcon,
    fixed: true,
    defaultOpen: true,
    items: e.profiles.map((p) => ({ id: `${e.extension}/${p}`, title: p, to: path(e.extension, p) })),
  }));
  if (!items.length) return null;
  return <SidebarSection label="Extensions" items={items} />;
}

const clock = (ms?: number) => {
  if (!ms) return '';
  const s = Math.round(ms / 1000);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const ss = String(s % 60).padStart(2, '0');
  return h ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`;
};
const spot = (r: ViewRow) => (r.season || r.episode ? `S${r.season ?? 0} E${r.episode ?? 0}` : '');

/** One extension, one profile: a tab per view. */
export function ExtensionPage() {
  const { id, profile } = useParams({ strict: false }) as { id: string; profile: string };
  const lists = useViews();
  const ext = lists.data?.find((e) => e.extension === id);
  const views = ext?.views ?? [];
  const prof = profile === '-' ? '' : profile;
  const [tab, setTab] = useState('');
  const cur = views.find((v) => v.id === tab) ?? views[0];
  return (
    <LumenLayout
      crumbs={[{ label: 'Extensions' }, { label: ext?.name ?? id }, { label: prof || 'no profile' }]}
      meta="Read only. Filled from what the server keeps; opening it calls nothing."
      intro={
        views.length > 0 && (
          <Tabs value={cur?.id} onValueChange={setTab}>
            <TabsList>
              {views.map((v) => (
                <TabsTrigger key={v.id} value={v.id}>{v.title}</TabsTrigger>
              ))}
            </TabsList>
          </Tabs>
        )
      }
      cards={cur ? [{ id: cur.id, title: cur.title, kind: 'table', children: <ViewTable id={id} view={cur.id} profile={prof} /> }] : []}
    />
  );
}

function ViewTable({ id, view, profile }: { id: string; view: string; profile: string }) {
  const q = useQuery({
    queryKey: ['ext-view', id, view, profile],
    queryFn: () => api<ViewPage>(`/admin/extensions/${encodeURIComponent(id)}/views/${encodeURIComponent(view)}?profile=${encodeURIComponent(profile)}`),
    refetchInterval: 30_000,
  });
  const d = q.data;
  let meta = '';
  if (d?.view.history) meta = `What Marquee recorded from plays on the TVs · ${d.items.length} titles`;
  else if (d?.kept_at) meta = `Kept ${ago(d.kept_at)}${d.old ? ' · old: renewed on the next look from a TV' : ' · fresh'} · ${d.items.length} items`;
  else if (d) meta = 'Nothing kept yet: it fills the first time a TV opens this row.';
  const err = q.isError ? <p className="p-4 text-destructive text-sm">{(q.error as Error).message}</p> : null;
  const table = !d ? null : d.view.history ? (
    <DetailsTable
      head={[{ label: 'Show', grow: true }, { label: 'Episode' }, { label: 'Resume at', right: true }, { label: 'Watched' }, { label: 'Updated', right: true, hideOnPhone: true }]}
      rows={d.items.map((r) => ({
        key: r.id,
        cells: [r.show || r.id, spot(r), r.length_ms ? `${clock(r.resume_ms)} / ${clock(r.length_ms)}` : '', r.watched ? <Badge key="w">Watched</Badge> : '–', r.updated ? ago(r.updated) : ''],
      }))}
    />
  ) : (
    <DetailsTable
      head={[{ label: '' }, { label: 'Title', grow: true }, { label: 'Episode' }, { label: 'Watched', right: true }, { label: 'Type', hideOnPhone: true }]}
      rows={d.items.map((r, i) => ({
        key: `${r.id}-${i}`,
        cells: [
          r.poster ? <img key="p" src={r.poster} alt="" className="h-12 w-auto rounded" loading="lazy" /> : '',
          r.show ? (r.title ? `${r.show} · ${r.title}` : r.show) : r.title,
          spot(r),
          r.progress ? `${r.progress}%` : '',
          r.type ?? '',
        ],
      }))}
    />
  );
  const empty = d && !d.items.length ? null : undefined;
  return (
    <div>
      {meta && <p className="px-4 pt-3 text-muted-foreground text-xs">{meta}</p>}
      {err ?? (empty === null ? null : table)}
    </div>
  );
}
