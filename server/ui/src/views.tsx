// Extension views (docs/extensions.md, "Cache and history"): what the server
// keeps of each extension per profile, as read-only tables. The sidebar lists
// Extensions > {extension · view} > profiles; nothing here calls an extension.
import { LumenLayout, SidebarSection } from '@columenlabs/lumen-ui';
import { Badge } from '@columenlabs/lumen-ui/ui/badge';
import { useQuery } from '@tanstack/react-query';
import { useParams } from '@tanstack/react-router';
import { Tabs, TabsList, TabsTrigger } from '@columenlabs/lumen-ui/ui/tabs';
import { type ReactNode, useState } from 'react';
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
    <Grid
      head={['Show', 'Episode', 'Resume at', 'Updated']}
      right={[false, false, true, true]}
      rows={d.items.map((r) => ({
        key: r.id,
        cells: [
          <Name key="n" main={r.show || r.id} />,
          <span key="e" className="text-muted-foreground">{spot(r)}</span>,
          r.watched ? <Badge key="w">Watched</Badge> : r.length_ms ? (
            <Bar key="b" pct={Math.round((100 * (r.resume_ms ?? 0)) / r.length_ms)} label={`${clock(r.resume_ms)} / ${clock(r.length_ms)}`} />
          ) : '',
          <span key="u" className="text-muted-foreground">{r.updated ? ago(r.updated) : ''}</span>,
        ],
      }))}
    />
  ) : (
    <Grid
      head={['Title', 'Episode', 'Watched']}
      right={[false, false, true]}
      rows={d.items.map((r, i) => ({
        key: `${r.id}-${i}`,
        cells: [
          <Name key="n" poster={r.poster ?? ''} main={r.show || r.title || r.id} sub={r.show && r.title ? r.title : r.type} />,
          <span key="e" className="text-muted-foreground">{spot(r)}</span>,
          r.progress ? <Bar key="b" pct={r.progress} label={`${r.progress}%`} /> : <span key="b" className="text-muted-foreground">–</span>,
        ],
      }))}
    />
  );
  const empty = d && !d.items.length ? null : undefined;
  return (
    <div>
      {meta && <p className="px-4 py-2 text-muted-foreground text-xs">{meta}</p>}
      {err ?? (empty === null ? null : table)}
    </div>
  );
}

/** A compact table: one tight line per row, hairline dividers, hover tint. */
function Grid({ head, right, rows }: { head: string[]; right: boolean[]; rows: { key: string; cells: ReactNode[] }[] }) {
  return (
    <table className="w-full text-sm">
      <thead>
        <tr className="border-b text-muted-foreground text-xs">
          {head.map((h, i) => (
            <th key={h} className={`px-4 py-2 font-medium ${right[i] ? 'text-right' : 'text-left'}`}>{h}</th>
          ))}
        </tr>
      </thead>
      <tbody>
        {rows.map((r) => (
          <tr key={r.key} className="border-b last:border-0 hover:bg-muted/40">
            {r.cells.map((c, i) => (
              <td key={i} className={`px-4 py-1.5 align-middle ${right[i] ? 'text-right' : ''} ${i === 0 ? 'w-full' : 'whitespace-nowrap'}`}>{c}</td>
            ))}
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** Title cell: small poster, name, and a quieter second line. */
function Name({ poster, main, sub }: { poster?: string; main: string; sub?: string }) {
  return (
    <div className="flex items-center gap-3">
      {poster !== undefined && (poster ? <img src={poster} alt="" className="h-9 w-6 shrink-0 rounded-sm object-cover" /> : <div className="h-9 w-6 shrink-0 rounded-sm bg-muted" />)}
      <div className="min-w-0 leading-tight">
        <div className="truncate font-medium">{main}</div>
        {sub && <div className="truncate text-muted-foreground text-xs">{sub}</div>}
      </div>
    </div>
  );
}

/** A thin progress bar with its number beside it. */
function Bar({ pct, label }: { pct: number; label: string }) {
  const w = Math.max(0, Math.min(100, pct));
  return (
    <div className="flex items-center justify-end gap-2">
      <div className="h-1.5 w-20 overflow-hidden rounded-full bg-muted"><div className="h-full rounded-full bg-primary" style={{ width: `${w}%` }} /></div>
      <span className="w-20 text-right text-muted-foreground text-xs tabular-nums">{label}</span>
    </div>
  );
}
