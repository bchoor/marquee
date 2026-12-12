// Overview, Scrub pictures, TVs and Settings: the server's own state, as in the
// approved mockup (LumenShell, LumenLayout cards, Lumen's Settings dialog).
import {
  ConnectionLogo,
  type ConnectionTest,
  DetailsTable,
  FactList,
  LumenConfirm,
  LumenConnection,
  LumenExpandList,
  LumenExpandRow,
  LumenLayout,
  NoteLine,
  SettingActions,
  SettingColumns,
  SettingField,
  SettingIcon,
  SettingValue,
  type SettingsGroupDef,
  Tile,
  TileRow,
} from '@columenlabs/lumen-ui';
import { Button } from '@columenlabs/lumen-ui/ui/button';
import { Badge } from '@columenlabs/lumen-ui/ui/badge';
import { Input } from '@columenlabs/lumen-ui/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@columenlabs/lumen-ui/ui/select';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@columenlabs/lumen-ui/ui/tabs';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  BellIcon,
  ImagesIcon,
  InfoIcon,
  KeyRoundIcon,
  PuzzleIcon,
  ServerIcon,
  TvIcon,
} from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { ago, api, bytes, json } from './api';

/* ---------- data ---------- */

type PictureSet = { key: string; title?: string; name?: string; from?: string; count: number; intervalS: number; width?: number; durationS?: number; bytes: number; stored: string };
type ScrubReport = { count: number; bytes: number; sets: PictureSet[] };
type TV = { name: string; app?: string; address?: string; lastSeen: string; live: boolean };
type Overview = {
  version: string;
  library: { server: string; movies: number; shows: number }[];
  notes: { title: string; note: string }[] | null;
};
type Field = { set: boolean; source?: 'page' | 'env'; value?: string; ends?: string };
type Test = { ok: boolean; detail: string; at: string };
type Settings = {
  integrations: Record<string, { fields: Record<string, Field>; test?: Test }>;
  scrub: { on: boolean };
};

const useScrub = () => useQuery({ queryKey: ['scrub'], queryFn: () => api<ScrubReport>('/admin/scrub'), refetchInterval: 30_000 });
const useTVs = () => useQuery({ queryKey: ['tvs'], queryFn: () => api<{ tvs: TV[] }>('/admin/tvs').then((r) => r.tvs), refetchInterval: 60_000 });
const useOverview = () => useQuery({ queryKey: ['overview'], queryFn: () => api<Overview>('/admin/overview') });
const useSettings = () => useQuery({ queryKey: ['settings'], queryFn: () => api<Settings>('/admin/settings') });

/** The warnings the Overview and the status bar show (TMDB has no key, …). */
export function useNotes() {
  return useOverview().data?.notes ?? [];
}

const setName = (s: number) => (s >= 60 ? 'One a minute' : `Every ${s} s`);
/** 1:20:05 or 4:05: a time in the film. */
const filmTime = (s: number) => {
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), x = Math.floor(s % 60);
  return h ? `${h}:${String(m).padStart(2, '0')}:${String(x).padStart(2, '0')}` : `${m}:${String(x).padStart(2, '0')}`;
};
const when = (at?: string) => (at && !at.startsWith('0001') ? new Date(at).toLocaleString() : '–');
const isLibrary = (x: PictureSet) => x.key.startsWith('jf-') || x.key.startsWith('em-');
const setTitle = (x: PictureSet) => x.title || (isLibrary(x) ? 'Library file' : 'Stream') + ` ${x.key.slice(3, 11)}`;

/* ---------- Scrub pictures ---------- */

// The sets the server holds. The TVs make them and hand them in; the server makes none.
function SetsTable({ sets, max }: { sets: PictureSet[]; max?: number }) {
  if (!sets.length) return <p className="p-4 text-muted-foreground text-sm">No scrub pictures yet. A TV makes them while it plays a film, then hands them in.</p>;
  return (
    <DetailsTable
      head={[
        { label: 'Title', grow: true },
        { label: 'Length', hideOnPhone: true },
        { label: 'Pictures', hideOnPhone: true },
        { label: 'Stored', hideOnPhone: true },
        { label: 'Size', right: true },
      ]}
      rows={sets.slice(0, max ?? sets.length).map((x) => ({
        key: x.key,
        cells: [
          <span key="t" className="truncate" title={x.name || x.title}>{setTitle(x)}</span>,
          x.durationS ? filmTime(x.durationS) : '–',
          `${x.count.toLocaleString()} · ${setName(x.intervalS)}`,
          when(x.stored),
          <span key="s" className="num">{bytes(x.bytes)}</span>,
        ],
      }))}
    />
  );
}

export function Pictures() {
  const q = useScrub();
  return (
    <LumenLayout
      crumbs={[{ label: 'Scrub pictures' }]}
      meta={q.data ? `${q.data.count.toLocaleString()} stored · ${bytes(q.data.bytes)}` : undefined}
      cards={[
        {
          id: 'list',
          title: 'Stored sets',
          kind: 'table',
          children: q.isError ? <p className="p-4 text-destructive text-sm">{(q.error as Error).message}</p> : <SetsTable sets={q.data?.sets ?? []} />,
        },
      ]}
    />
  );
}

/* ---------- TVs ---------- */

function TvTable({ tvs }: { tvs: TV[] }) {
  if (!tvs.length) return <p className="p-4 text-muted-foreground text-sm">No TV has used this server yet.</p>;
  return (
    <DetailsTable
      head={[{ label: 'TV', grow: true }, { label: 'App' }, { label: 'Live updates', hideOnPhone: true }, { label: 'Last seen', right: true }]}
      rows={tvs.map((t) => ({
        key: t.name,
        cells: [t.name, t.app ? `v${t.app}` : '–', t.live ? 'Connected' : 'Idle', ago(t.lastSeen)],
      }))}
    />
  );
}

type Pending = { code: string; name: string; address: string; ageS: number };

// TVs that asked to pair and wait for someone to say yes
function PairRequests() {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['pair'], queryFn: () => api<{ pending: Pending[] }>('/admin/pair').then((r) => r.pending), refetchInterval: 3_000 });
  const act = async (code: string, what: 'approve' | 'deny') => {
    await api(`/admin/pair/${encodeURIComponent(code)}/${what}`, { method: 'POST' });
    await qc.invalidateQueries({ queryKey: ['pair'] });
  };
  const list = q.data ?? [];
  if (!list.length) return <p className="p-4 text-muted-foreground text-sm">No TV is asking to pair. On a TV, open Settings, Server token, Pair.</p>;
  return (
    <div className="divide-y">
      {list.map((p) => (
        <div key={p.code} className="flex items-center justify-between gap-3 p-4 text-sm">
          <span>
            <span className="font-mono text-base tracking-widest">{p.code}</span>
            <span className="ml-3 text-muted-foreground">{p.name || 'A TV'} · {p.address} · {p.ageS}s ago</span>
          </span>
          <span className="flex gap-2">
            <Button size="sm" onClick={() => act(p.code, 'approve')}>Approve</Button>
            <Button size="sm" variant="outline" onClick={() => act(p.code, 'deny')}>Deny</Button>
          </span>
        </div>
      ))}
    </div>
  );
}

export function Tvs() {
  const q = useTVs();
  return (
    <LumenLayout
      crumbs={[{ label: 'TVs' }]}
      cards={[{ id: 'pair', title: 'TVs asking to pair', kind: 'table', children: <PairRequests /> }, { id: 'tvs', title: 'TVs that use this server', kind: 'table', children: q.isError ? <p className="p-4 text-destructive text-sm">{(q.error as Error).message}</p> : <TvTable tvs={q.data ?? []} /> }]}
    />
  );
}

/* ---------- Overview ---------- */

export function Overview() {
  const o = useOverview();
  const sc = useScrub();
  const tv = useTVs();
  const lib = o.data?.library ?? [];
  const movies = lib.reduce((n, l) => n + l.movies, 0);
  const shows = lib.reduce((n, l) => n + l.shows, 0);
  const films = sc.data?.sets.length ?? 0;
  return (
    <LumenLayout
      crumbs={[{ label: 'Overview' }]}
      meta={o.data ? `Marquee Server ${o.data.version}` : undefined}
      cards={[
        {
          id: 'now',
          title: 'Right now',
          children: (
            <div className="flex flex-col gap-3">
              <TileRow>
                <Tile label="Library" value={lib.length ? `${movies.toLocaleString()} films` : 'None'} caption={lib.length ? `${shows.toLocaleString()} shows on ${lib.map((l) => l.server).join(' and ')}` : 'Add Jellyfin under Settings'} />
                <Tile label="Scrub pictures" value={`${films.toLocaleString()} stored`} caption="Made by the TVs" />
                <Tile label="Cache" value={bytes(sc.data?.bytes ?? 0)} caption={`${films} ${films === 1 ? 'file' : 'files'}`} />
              </TileRow>
              {(o.data?.notes ?? []).map((n) => <NoteLine key={n.title} icon={InfoIcon} title={n.title} note={n.note} />)}
              {o.isError && <NoteLine icon={InfoIcon} title="Could not read the server." note={(o.error as Error).message} />}
            </div>
          ),
        },
        { id: 'sets', title: 'Scrub pictures', icon: ImagesIcon, kind: 'table', children: <SetsTable sets={sc.data?.sets ?? []} max={6} /> },
        { id: 'tvs', title: 'TVs', icon: TvIcon, kind: 'table', children: <TvTable tvs={tv.data ?? []} /> },
      ]}
    />
  );
}

/* ---------- Settings ---------- */

/** After a save the server restarts itself; wait until it answers again. */
async function restarted() {
  await new Promise((r) => setTimeout(r, 1500));
  for (let i = 0; i < 30; i++) {
    try {
      const r = await fetch('/healthz', { cache: 'no-store' });
      if (r.ok) return;
    } catch {
      /* still restarting */
    }
    await new Promise((r) => setTimeout(r, 1000));
  }
}

function useSave(id: string) {
  const qc = useQueryClient();
  return async (vals: Record<string, string>) => {
    await api(`/admin/settings/${id}`, json('PUT', vals, 30_000));
    await restarted();
    await qc.invalidateQueries();
  };
}

function useTest(id: string) {
  const qc = useQueryClient();
  return async () => {
    await api(`/admin/settings/${id}/test`, { method: 'POST', timeoutMs: 20_000 });
    await qc.invalidateQueries({ queryKey: ['settings'] });
  };
}

const asTest = (t?: Test): ConnectionTest | null => (t ? { at: t.at, ok: t.ok, detail: t.ok ? t.detail : null, error: t.ok ? null : t.detail } : null);
const isSet = (f?: Field) => !!f?.set;
const fromEnv = (fs: Field[]) => fs.some((f) => f.source === 'env') && !fs.some((f) => f.source === 'page');
const envNote = 'Set in the container. A value saved here wins over it.';

/** Tests each set integration once when Settings opens, so every row says whether it works. */
function useFirstTests(s?: Settings) {
  const qc = useQueryClient();
  const [done, setDone] = useState(false);
  useEffect(() => {
    if (!s || done) return;
    setDone(true);
    const ids = Object.entries(s.integrations)
      .filter(([id, v]) => id !== 'pictures' && !v.test && Object.values(v.fields).some((f) => f.set))
      .map(([id]) => id);
    Promise.all(ids.map((id) => api(`/admin/settings/${id}/test`, { method: 'POST', timeoutMs: 20_000 }).catch(() => null))).then(() =>
      qc.invalidateQueries({ queryKey: ['settings'] }),
    );
  }, [s, done, qc]);
}

function ServerConn({ s, id, name, info, prefix, getUrl }: { s: Settings; id: string; name: string; info: string; prefix: string; getUrl?: string }) {
  const it = s.integrations[id];
  const url = it.fields[`${prefix}_URL`];
  const key = it.fields[`${prefix}_API_KEY`];
  const save = useSave(id);
  const test = useTest(id);
  return (
    <LumenConnection
      id={id}
      name={name}
      logo={<ConnectionLogo text={name[0]} />}
      ways={[
        {
          id: 'server',
          label: 'Server and key',
          icon: ServerIcon,
          info,
          set: isSet(url) && isSet(key),
          ident: url?.value?.replace(/^https?:\/\//, ''),
          test: asTest(it.test),
          note: fromEnv([url, key].filter(Boolean) as Field[]) ? envNote : undefined,
          fields: [
            { id: `${prefix}_URL`, label: 'Address', placeholder: 'http://media-server.local:8096' },
            { id: `${prefix}_API_KEY`, label: 'API key', secret: true },
          ],
          getUrl,
          onSave: save,
          onTest: test,
          onRemove: () => save({ [`${prefix}_URL`]: '', [`${prefix}_API_KEY`]: '' }),
        },
      ]}
    />
  );
}

function KeyConn({ s, id, name, env, label, url, info }: { s: Settings; id: string; name: string; env: string; label: string; url: string; info: string }) {
  const it = s.integrations[id];
  const f = it.fields[env];
  const save = useSave(id);
  const test = useTest(id);
  return (
    <LumenConnection
      id={id}
      name={name}
      logo={<ConnectionLogo text={name[0]} />}
      ways={[
        {
          id: 'key',
          label: 'API key',
          icon: KeyRoundIcon,
          info,
          set: isSet(f),
          ident: f?.ends ? `••••${f.ends}` : undefined,
          test: asTest(it.test),
          note: fromEnv([f]) ? envNote : undefined,
          fields: [{ id: env, label, secret: true }],
          getUrl: url,
          onSave: save,
          onTest: test,
          onRemove: () => save({ [env]: '' }),
        },
      ]}
    />
  );
}

function Integrations() {
  const q = useSettings();
  useFirstTests(q.data);
  if (q.isError) return <p className="text-destructive text-sm">{(q.error as Error).message}</p>;
  if (!q.data) return <p className="text-muted-foreground text-sm">Loading…</p>;
  const s = q.data;
  return (
    <LumenExpandList defaultOpen="jellyfin">
      <ServerConn s={s} id="jellyfin" name="Jellyfin" prefix="JELLYFIN" info="Your film and show library. Its own scrub pictures are passed on to the TVs." />
      <KeyConn s={s} id="tmdb" name="TMDB" env="TMDB_TOKEN" label="TMDB API key or read token" url="https://www.themoviedb.org/settings/api" info="Search, Discover, browsing rows and artwork." />
    </LumenExpandList>
  );
}

function PicturesSettings() {
  const q = useSettings();
  const sc = useScrub();
  const qc = useQueryClient();
  const s = q.data?.scrub;
  if (!s) return <p className="text-muted-foreground text-sm">Loading…</p>;
  const files = sc.data?.sets.length ?? 0;
  return (
    <div className="flex flex-col gap-4">
      {!s.on && <NoteLine icon={InfoIcon} title="Scrub pictures are off." note="SCRUB_ENABLED is false." />}
      <LumenExpandList>
        <LumenExpandRow id="cache" name="Cache" meta={`${files} ${files === 1 ? 'file' : 'files'} · ${bytes(sc.data?.bytes ?? 0)}`} icon={<SettingIcon icon={ImagesIcon} />} health="works">
          <div className="flex items-center justify-between gap-3 py-2 text-sm">
            <span className="text-muted-foreground">Pictures are kept for good, per exact file.</span>
            <LumenConfirm
              title="Clear the cache?"
              description="Every scrub picture is deleted. TVs make them again the next time they play each file."
              action="Clear cache"
              onConfirm={async () => {
                await api('/admin/scrub', { method: 'DELETE' });
                await qc.invalidateQueries({ queryKey: ['scrub'] });
              }}
            >
              <Button size="sm" variant="outline" disabled={!files}>Clear cache…</Button>
            </LumenConfirm>
          </div>
        </LumenExpandRow>
      </LumenExpandList>
    </div>
  );
}

function TvsSettings() {
  const q = useTVs();
  const qc = useQueryClient();
  const tvs = q.data ?? [];
  if (!tvs.length) return <p className="text-muted-foreground text-sm">No TV has used this server yet.</p>;
  return (
    <LumenExpandList>
      {tvs.map((t) => (
        <LumenExpandRow
          key={t.name}
          id={t.name}
          name={t.name}
          meta={[t.app && `v${t.app}`, `seen ${ago(t.lastSeen)}`].filter(Boolean).join(' · ')}
          icon={<SettingIcon icon={TvIcon} />}
          health={t.live ? 'works' : null}
        >
          <div className="flex items-center justify-between gap-3 py-2 text-sm">
            <span className="text-muted-foreground">{t.live ? 'Connected for live updates.' : 'Not connected now.'}</span>
            <Button
              size="sm"
              variant="outline"
              onClick={async () => {
                await api(`/admin/tvs/${encodeURIComponent(t.name)}`, { method: 'DELETE' });
                await qc.invalidateQueries({ queryKey: ['tvs'] });
              }}
            >
              Forget this TV
            </Button>
          </div>
        </LumenExpandRow>
      ))}
    </LumenExpandList>
  );
}

/* ---------- Extensions ---------- */

type ExtensionEntry = {
  id: string;
  source: string;
  version: string;
  sha256: string;
  enabled: boolean;
  granted_hosts: string[];
  granted_secrets: string[];
  prev?: { version: string };
};
type ExtensionStatus = {
  id: string;
  kind: 'wasm' | 'http';
  up: boolean;
  disabled?: boolean;
  error?: string;
  origin?: 'env' | 'added';
  host?: string;
  manifest?: { name: string; version: string; settings_page?: boolean; profile_map?: boolean; signin?: string[]; capabilities?: string[] };
};
type ExtensionCheck = {
  staged: string;
  sha256: string;
  source: string;
  update_of?: string;
  new_hosts: string[];
  new_secrets: string[];
  warnings?: string[];
  manifest: { id: string; name: string; version: string; allowed_hosts?: string[]; secrets?: { id: string; label?: string }[] };
};
type ExtensionSecret = { id: string; label?: string; set: boolean; from: string; env: string };

const useExtensions = () => useQuery({ queryKey: ['extensions'], queryFn: () => api<{ installed: ExtensionEntry[]; extensions: ExtensionStatus[] }>('/admin/extensions') });

/** What a checked extension asks for, shown before Install. */
function CheckSummary({ c }: { c: ExtensionCheck }) {
  const m = c.manifest;
  return (
    <FactList
      facts={[
        { label: 'Extension', value: `${m.name} ${m.version}${c.update_of ? ` (now ${c.update_of})` : ''}` },
        { label: 'sha256', value: `${c.sha256.slice(0, 12)}…` },
        { label: 'Wants to reach', value: (m.allowed_hosts ?? []).join(', ') || 'nothing', wrap: true },
        { label: 'Reads secrets', value: (m.secrets ?? []).map((s) => s.id).join(', ') || 'none', wrap: true },
      ]}
    />
  );
}

/** Checks a source, shows what it asks for, installs on confirm. An update that asks for more needs a second confirm. */
function useInstall() {
  const qc = useQueryClient();
  const [check, setCheck] = useState<ExtensionCheck>();
  const [more, setMore] = useState(false);
  const moreRef = useRef(false); // set before the first dialog closes, so closing it does not drop the check
  const [err, setErr] = useState<string>();
  const run = async (f: () => Promise<ExtensionCheck>) => {
    setErr(undefined);
    try {
      setCheck(await f());
    } catch (e) {
      setErr((e as Error).message);
    }
  };
  const install = async (confirmNew: boolean) => {
    if (!check) return;
    const asksMore = check.update_of && (check.new_hosts.length || check.new_secrets.length);
    if (!confirmNew && (asksMore || check.warnings?.length)) {
      moreRef.current = true;
      setMore(true);
      return;
    }
    await api('/admin/extensions/install', json('POST', { staged: check.staged, source: check.source, confirm_new: confirmNew }, 60_000));
    moreRef.current = false;
    setCheck(undefined);
    setMore(false);
    await qc.invalidateQueries({ queryKey: ['extensions'] });
  };
  const dialogs = check && (
    <>
      <LumenConfirm
        open={!!check && !more}
        onOpenChange={(o) => !o && !moreRef.current && setCheck(undefined)}
        destructive={false}
        title={check.update_of ? `Update ${check.manifest.name}?` : `Install ${check.manifest.name}?`}
        description={<CheckSummary c={check} />}
        action={check.update_of ? 'Update' : 'Install'}
        onConfirm={() => install(false)}
        problem={(e) => (e as Error).message}
      />
      <LumenConfirm
        open={more}
        onOpenChange={(o) => {
          if (!o) {
            moreRef.current = false;
            setMore(false);
            setCheck(undefined);
          }
        }}
        destructive={false}
        title={check.update_of ? 'This update asks for more' : 'Check before installing'}
        description={[
          ...(check.warnings ?? []).map((w) => `Note: ${w}`),
          check.update_of && check.new_hosts.length && `New hosts: ${check.new_hosts.join(', ')}`,
          check.update_of && check.new_secrets.length && `New secrets: ${check.new_secrets.join(', ')}`,
        ]
          .filter(Boolean)
          .join('. ')}
        action={check.update_of ? 'Allow and update' : 'Install anyway'}
        onConfirm={() => install(true)}
        problem={(e) => (e as Error).message}
      />
    </>
  );
  return { run, dialogs, err };
}

function AddExtension() {
  const [src, setSrc] = useState('');
  const { run, dialogs, err } = useInstall();
  return (
    <div className="flex flex-col gap-3">
      <SettingField label="From a URL or file path" info="A .wasm file: https://… (a release asset) or file:///… on the server.">
        <div className="flex gap-2">
          <Input value={src} placeholder="https://…/extension.wasm" onChange={(e) => setSrc(e.target.value)} />
          <Button size="sm" variant="outline" disabled={!src.trim()} onClick={() => run(() => api<ExtensionCheck>('/admin/extensions/check', json('POST', { source: src.trim() }, 120_000)))}>
            Check
          </Button>
        </div>
      </SettingField>
      <SettingField label="Upload a file" info="A .wasm extension from your computer.">
        <Input
          type="file"
          accept=".wasm,application/wasm"
          onChange={(e) => {
            const f = e.target.files?.[0];
            if (f) run(() => api<ExtensionCheck>('/admin/extensions/check', { method: 'POST', headers: { 'Content-Type': 'application/wasm' }, body: f, timeoutMs: 120_000 }));
            e.target.value = '';
          }}
        />
      </SettingField>
      {err && <p className="text-destructive text-xs">{err}</p>}
      {dialogs}
    </div>
  );
}

function ExtensionSecrets({ id, signin }: { id: string; signin: boolean }) {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['extensions', id, 'secrets'], queryFn: () => api<{ secrets: ExtensionSecret[] }>(`/admin/extensions/${id}/secrets`) });
  const [vals, setVals] = useState<Record<string, string>>({});
  const [editing, setEditing] = useState<string>();
  const list = q.data?.secrets ?? [];
  if (!list.length) return null;
  return (
    <div className="flex flex-col gap-1">
      <p className="font-medium">Account</p>
      {signin && (
        <SettingField label="Sign-in">
          <span className="text-sm">{list.some((s) => s.set) ? 'Signed in ✓' : 'Not signed in'}</span>
        </SettingField>
      )}
      {list.map((s) => (
        <SettingField key={s.id} label={s.label || s.id} info={`Or set ${s.env} in the container, which wins.`}>
          {s.set && editing !== s.id ? (
            <SettingValue value="••••••" label={s.label || s.id} onReplace={() => setEditing(s.id)} replaceLabel="Edit" />
          ) : (
            <div className="flex gap-2">
              <Input type="password" value={vals[s.id] ?? ''} placeholder={s.set ? `set (${s.from})` : 'not set'} onChange={(e) => setVals({ ...vals, [s.id]: e.target.value })} />
              <Button
                size="sm"
                variant="outline"
                disabled={!vals[s.id]}
                onClick={async () => {
                  await api(`/admin/extensions/${id}/secrets/${s.id}`, json('PUT', { value: vals[s.id] }));
                  setVals({ ...vals, [s.id]: '' });
                  setEditing(undefined);
                  await qc.invalidateQueries({ queryKey: ['extensions', id, 'secrets'] });
                }}
              >
                Save
              </Button>
            </div>
          )}
        </SettingField>
      ))}
    </div>
  );
}

/** The extension's own settings form (its GET /settings), as the extension declares it. Secrets are never shown back. */
type SettingFieldDef = { id: string; label?: string; type: 'text' | 'secret' | 'bool' | 'list'; value?: unknown; set: boolean };

type TvProfile = { key: string; name: string; account: string };
type ProfileMap = { options: { id: string; name: string; note?: string }[]; picked: string; in_use?: string; by?: string; error?: string };
const AUTO = '__none__';

/** Which of the extension account's own profiles each TV profile uses (docs/extensions.md, profile-map). */
function ProfileMapping({ id }: { id: string }) {
  const qc = useQueryClient();
  const tv = useQuery({ queryKey: ['profiles'], queryFn: () => api<{ profiles: TvProfile[] }>('/admin/profiles'), retry: false });
  const profiles = tv.data?.profiles ?? [];
  const maps = useQuery({
    queryKey: ['extensions', id, 'profile-map', profiles.map((p) => p.key).join('|')],
    enabled: tv.isSuccess,
    retry: false,
    queryFn: async () => {
      const keys = profiles.length ? profiles.map((p) => p.key) : [''];
      const out: Record<string, ProfileMap> = {};
      await Promise.all(keys.map(async (k) => (out[k] = await api<ProfileMap>(`/extensions/${id}/settings/profile-map?profile=${encodeURIComponent(k)}`))));
      return out;
    },
  });
  const [msg, setMsg] = useState<string>();
  if (tv.isError || maps.isError) return <p className="text-destructive text-xs">{((tv.error ?? maps.error) as Error).message}</p>;
  const m = maps.data;
  if (!m) return null;
  // no TV has reported its profiles yet: say so, with no stand-in row
  if (!profiles.length)
    return (
      <div className="flex flex-col gap-2">
        <p className="font-medium">Profile mapping</p>
        <p className="text-muted-foreground text-xs">No profiles yet. Each TV lists its Nuvio and Stremio profiles here once it runs v0.3.17 or newer and opens Who's watching?</p>
      </div>
    );
  const rows: TvProfile[] = profiles;
  const options = (m[rows[0].key] ?? Object.values(m)[0])?.options ?? [];
  const accounts = [...new Set(rows.map((r) => r.account))];
  const pick = async (key: string, v: string) => {
    setMsg(undefined);
    try {
      await api(`/extensions/${id}/settings/profile-map?profile=${encodeURIComponent(key)}`, json('PUT', { id: v === AUTO ? '' : v }));
      await qc.invalidateQueries({ queryKey: ['extensions', id, 'profile-map'] });
    } catch (e) {
      setMsg((e as Error).message);
    }
  };
  return (
    <div className="flex flex-col gap-2">
      <p className="font-medium">Profile mapping</p>
      {accounts.map((acc) => (
        <div key={acc} className="flex flex-col">
          {acc && <p className="text-muted-foreground text-xs">{acc} account</p>}
          <SettingColumns columns={1} max="14rem">
          {rows
            .filter((r) => r.account === acc)
            .map((r) => {
              const cur = m[r.key];
              const used = options.find((o) => o.id === cur?.in_use);
              return (
                <SettingField key={r.key || 'first'} label={r.name || 'Profile'} info={used ? `In use: ${used.name}${cur?.by ? ` (${cur.by})` : ''}` : (cur?.error ?? cur?.by)}>
                  <Select value={cur?.picked ? cur.picked : AUTO} onValueChange={(v) => pick(r.key, v)}>
                    <SelectTrigger size="sm" className="w-full">
                      <SelectValue />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem value={AUTO}>None</SelectItem>
                      {options.map((o) => (
                        <SelectItem key={o.id} value={o.id}>
                          {o.name}
                          {o.note ? ` (${o.note})` : ''}
                        </SelectItem>
                      ))}
                    </SelectContent>
                  </Select>
                </SettingField>
              );
            })}
          </SettingColumns>
        </div>
      ))}
      <p className="text-muted-foreground text-xs">Read live from the account, so a new profile appears by itself. None: that profile has no Hulu.</p>
      {msg && <p className="text-destructive text-xs">{msg}</p>}
    </div>
  );
}

function ExtensionSettingsForm({ id }: { id: string }) {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['extensions', id, 'settings'], queryFn: () => api<{ fields: SettingFieldDef[] }>(`/admin/extensions/${id}/settings`), retry: false });
  const [vals, setVals] = useState<Record<string, unknown>>({});
  const [msg, setMsg] = useState<{ ok: boolean; text: string }>();
  if (q.isError) return <p className="text-destructive text-xs">{(q.error as Error).message}</p>;
  const fields = q.data?.fields ?? [];
  if (!fields.length) return null;
  const dirty = Object.keys(vals).length > 0;
  const shown = (f: SettingFieldDef) => (f.id in vals ? vals[f.id] : f.value);
  return (
    <div className="flex flex-col gap-3">
      {fields.map((f) => (
        <SettingField key={f.id} label={f.label || f.id}>
          {f.type === 'bool' ? (
            <input type="checkbox" className="size-4" checked={!!shown(f)} onChange={(e) => setVals({ ...vals, [f.id]: e.target.checked })} />
          ) : f.type === 'list' ? (
            <Input value={Array.isArray(shown(f)) ? (shown(f) as string[]).join(', ') : String(shown(f) ?? '')} placeholder="one, two" onChange={(e) => setVals({ ...vals, [f.id]: e.target.value.split(',').map((x) => x.trim()).filter(Boolean) })} />
          ) : (
            <Input
              type={f.type === 'secret' ? 'password' : 'text'}
              value={String(shown(f) ?? '')}
              placeholder={f.type === 'secret' ? (f.set ? 'set' : 'not set') : ''}
              onChange={(e) => setVals({ ...vals, [f.id]: e.target.value })}
            />
          )}
        </SettingField>
      ))}
      <div className="flex items-center gap-2">
        <Button
          size="sm"
          variant="outline"
          disabled={!dirty}
          onClick={async () => {
            setMsg(undefined);
            try {
              await api(`/admin/extensions/${id}/settings`, json('PUT', vals, 20_000));
              setVals({});
              setMsg({ ok: true, text: 'Saved' });
              await qc.invalidateQueries({ queryKey: ['extensions', id, 'settings'] });
            } catch (e) {
              setMsg({ ok: false, text: (e as Error).message });
            }
          }}
        >
          Save
        </Button>
        {msg && <span className={msg.ok ? 'text-xs' : 'text-destructive text-xs'}>{msg.text}</span>}
      </div>
    </div>
  );
}

type TestResult = { ok: boolean; steps: { name: string; ok: boolean; detail: string }[]; at: string };

/** Calls the extension's GET /manifest (and /download/queue for a download extension) and says OK or why not. */
function ExtensionTest({ id }: { id: string }) {
  const qc = useQueryClient();
  const [res, setRes] = useState<TestResult>();
  const [err, setErr] = useState<string>();
  const [busy, setBusy] = useState(false);
  return (
    <div className="flex flex-col gap-2" data-testid={`test-${id}`}>
      <div className="flex items-center gap-2">
        <Button
          size="sm"
          variant="outline"
          disabled={busy}
          onClick={async () => {
            setBusy(true);
            setErr(undefined);
            try {
              setRes(await api<TestResult>(`/admin/extensions/${id}/test`, { method: 'POST', timeoutMs: 35_000 }));
              await qc.invalidateQueries({ queryKey: ['extensions'] });
            } catch (e) {
              setRes(undefined);
              setErr((e as Error).message);
            } finally {
              setBusy(false);
            }
          }}
        >
          {busy ? 'Testing…' : 'Test'}
        </Button>
        {res && <Badge variant={res.ok ? 'success' : 'destructive'}>{res.ok ? 'OK' : 'Failed'}</Badge>}
      </div>
      {res?.steps.map((t) => (
        <p key={t.name} className={t.ok ? 'text-muted-foreground text-xs' : 'text-destructive text-xs'}>
          {t.ok ? 'OK' : 'Failed'}: {t.name} · {t.detail}
        </p>
      ))}
      {err && <p className="text-destructive text-xs">{err}</p>}
    </div>
  );
}

/* ---------- Browse ---------- */

type CatalogExtension = {
  id: string;
  name: string;
  description: string;
  version?: string;
  kinds: string[];
  capabilities: string[];
  send: boolean;
  env?: string[];
  default_listen?: string;
  run?: Record<string, string>;
  wasm?: string;
  catalog: string;
  installed: boolean;
  up: boolean;
  installed_kind?: string;
  installed_version?: string;
};
type BrowseResult = { catalogs: { url: string; host: string; ok: boolean; error?: string; count: number }[]; extensions: CatalogExtension[] };
type CatalogList = { catalogs: { url: string; host: string; has_token: boolean }[]; default: boolean };

const KIND_WORDS: Record<string, string> = { movie: 'movies', episode: 'episodes', event: 'events' };
const PLAY_CAPS = ['stream', 'catalog', 'signin', 'license'];

function What({ p }: { p: CatalogExtension }) {
  const play = p.capabilities.some((c) => PLAY_CAPS.includes(c));
  const dl = p.capabilities.includes('download');
  return (
    <div className="flex flex-wrap items-center gap-1">
      {play && <Badge variant="info">Play</Badge>}
      {dl && <Badge variant="secondary">Download</Badge>}
      {p.kinds.length > 0 && <span className="text-muted-foreground text-xs">{p.kinds.map((k) => KIND_WORDS[k] ?? k).join(', ')}</span>}
    </div>
  );
}

/** Registers a running extension service by its base address, with no restart. */
function AddByAddress({ p, onDone }: { p?: CatalogExtension; onDone: () => void }) {
  const [url, setUrl] = useState('');
  const [err, setErr] = useState<string>();
  const [busy, setBusy] = useState(false);
  return (
    <div className="flex flex-col gap-1">
      <div className="flex gap-2">
        <Input
          value={url}
          aria-label={p ? `Address of ${p.id}` : 'Extension address'}
          placeholder={`http://host${p?.default_listen ?? ':8100'}`}
          onChange={(e) => setUrl(e.target.value)}
        />
        <Button
          size="sm"
          variant="outline"
          disabled={!url.trim() || busy}
          onClick={async () => {
            setBusy(true);
            setErr(undefined);
            try {
              await api('/admin/extensions/http', json('POST', { url: url.trim() }, 20_000));
              setUrl('');
              onDone();
            } catch (e) {
              setErr((e as Error).message);
            } finally {
              setBusy(false);
            }
          }}
        >
          Add by address
        </Button>
      </div>
      {err && <p className="text-destructive text-xs">{err}</p>}
    </div>
  );
}

function CatalogEditor() {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['extensions', 'catalogs'], queryFn: () => api<CatalogList>('/admin/extensions/catalogs') });
  const [url, setUrl] = useState('');
  const [token, setToken] = useState('');
  const [err, setErr] = useState<string>();
  const save = async (body: unknown) => {
    setErr(undefined);
    try {
      await api('/admin/extensions/catalogs', json('PUT', body));
      await qc.invalidateQueries({ queryKey: ['extensions', 'catalogs'] });
      await qc.invalidateQueries({ queryKey: ['extensions', 'browse'] });
    } catch (e) {
      setErr((e as Error).message);
    }
  };
  const list = q.data?.catalogs ?? [];
  return (
    <div className="flex flex-col gap-2">
      {list.map((c) => (
        <div key={c.url} className="flex items-center gap-2 text-xs">
          <span className="min-w-0 flex-1 truncate" title={c.host}>
            {c.url}
            {c.has_token ? ' · token set' : ''}
          </span>
          <Button size="sm" variant="outline" onClick={() => save({ catalogs: list.filter((x) => x.url !== c.url).map((x) => ({ url: x.url })) })}>
            Remove
          </Button>
        </div>
      ))}
      <SettingField label="Add a catalog" info="A catalog.json address. The token is for a private GitHub repo and is only sent to GitHub.">
        <div className="flex flex-col gap-2">
          <Input value={url} placeholder="https://…/catalog.json" aria-label="Catalog address" onChange={(e) => setUrl(e.target.value)} />
          <div className="flex gap-2">
            <Input type="password" value={token} placeholder="token (optional)" aria-label="Catalog token" onChange={(e) => setToken(e.target.value)} />
            <Button
              size="sm"
              variant="outline"
              disabled={!url.trim()}
              onClick={async () => {
                await save({ catalogs: [...list.map((x) => ({ url: x.url })), { url: url.trim(), token }] });
                setUrl('');
                setToken('');
              }}
            >
              Add catalog
            </Button>
          </div>
        </div>
      </SettingField>
      {q.data && !q.data.default && (
        <div>
          <Button size="sm" variant="outline" onClick={() => save({ reset: true })}>
            Back to the default catalog
          </Button>
        </div>
      )}
      {err && <p className="text-destructive text-xs">{err}</p>}
    </div>
  );
}

function BrowseExtensions() {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['extensions', 'browse'], queryFn: () => api<BrowseResult>('/admin/extensions/browse', { timeoutMs: 25_000 }), retry: false });
  const { run, dialogs, err } = useInstall();
  const [open, setOpen] = useState<string>();
  const done = async () => {
    setOpen(undefined);
    await qc.invalidateQueries({ queryKey: ['extensions'] });
  };
  return (
    <div className="flex flex-col gap-4">
      {q.isError && <p className="text-destructive text-sm">{(q.error as Error).message}</p>}
      {!q.data && !q.isError && <p className="text-muted-foreground text-sm">Loading…</p>}
      {q.data?.catalogs.filter((c) => !c.ok).map((c) => (
        <p key={c.url} className="text-destructive text-xs">
          Catalog at {c.host}: {c.error}
        </p>
      ))}
      <div className="flex flex-col gap-2" data-testid="browse-list">
        {q.data?.extensions.map((p) => (
          <div key={p.id} className="flex flex-col gap-2 rounded-md border p-3" data-testid={`browse-${p.id}`}>
            <div className="flex items-start gap-3">
              <div className="flex min-w-0 flex-1 flex-col gap-1">
                <div className="flex items-center gap-2">
                  <span className="font-medium text-sm">{p.name}</span>
                  <span className="text-muted-foreground text-xs">{p.id}</span>
                </div>
                <p className="text-muted-foreground text-xs">{p.description}</p>
                <What p={p} />
              </div>
              {p.installed ? (
                <Badge variant={p.up ? 'success' : 'warning'}>{p.up ? 'Installed · up' : 'Installed · down'}</Badge>
              ) : p.wasm ? (
                <Button size="sm" variant="outline" onClick={() => run(() => api<ExtensionCheck>('/admin/extensions/check', json('POST', { source: p.wasm }, 120_000)))}>
                  Install
                </Button>
              ) : (
                <Button size="sm" variant="outline" onClick={() => setOpen(open === p.id ? undefined : p.id)}>
                  Install
                </Button>
              )}
            </div>
            {open === p.id && !p.installed && (
              <div className="flex flex-col gap-2 text-xs">
                <p className="text-muted-foreground">
                  This one runs as its own service. Start it{p.run?.docker ? ' (Docker)' : ''}, then give its address. It is read from its own environment: {(p.env ?? []).join(', ') || 'none'}.
                </p>
                {p.run?.go && <code className="bg-muted rounded px-2 py-1">{p.run.go}</code>}
                {p.run?.docker && <code className="bg-muted rounded px-2 py-1">{p.run.docker}</code>}
                <AddByAddress p={p} onDone={done} />
              </div>
            )}
          </div>
        ))}
        {q.data && q.data.extensions.length === 0 && <p className="text-muted-foreground text-sm">No extensions in the catalogs.</p>}
      </div>
      {err && <p className="text-destructive text-xs">{err}</p>}
      {dialogs}
      <SettingField label="An extension that is not in a catalog" info="The base address of a running extension service, such as http://host:8100. Its id comes from its manifest.">
        <AddByAddress onDone={done} />
      </SettingField>
      <details>
        <summary className="cursor-pointer text-sm">Catalogs</summary>
        <div className="pt-2">
          <CatalogEditor />
        </div>
      </details>
    </div>
  );
}

function ExtensionRow({ e, st }: { e?: ExtensionEntry; st?: ExtensionStatus }) {
  const qc = useQueryClient();
  const { run, dialogs, err } = useInstall();
  const [problem, setProblem] = useState<string>();
  const id = (e?.id ?? st?.id) as string;
  const refresh = () => qc.invalidateQueries({ queryKey: ['extensions'] });
  const act = async (f: () => Promise<unknown>) => {
    setProblem(undefined);
    try {
      await f();
      await refresh();
    } catch (x) {
      setProblem((x as Error).message);
    }
  };
  const [test, setTest] = useState<{ at: string; ok: boolean; detail?: string; error?: string } | null>(null);
  const runTest = async () => {
    try {
      const r = await api<TestResult>(`/admin/extensions/${id}/test`, { method: 'POST', timeoutMs: 35_000 });
      setTest({ at: r.at, ok: r.ok, detail: r.steps.map((t) => `${t.name}: ${t.detail}`).join(' · ') });
      await refresh();
    } catch (x) {
      setTest({ at: new Date().toISOString(), ok: false, error: (x as Error).message });
    }
  };
  const health = e && !e.enabled ? null : st?.up ? 'works' : 'failed';
  const version = e?.version ?? st?.manifest?.version;
  return (
    <LumenExpandRow
      id={id}
      name={st?.manifest?.name ?? id}
      meta={[version, e ? (e.enabled ? (st?.up ? 'up' : 'down') : 'off') : 'HTTP service'].filter(Boolean).join(' · ')}
      icon={<SettingIcon icon={PuzzleIcon} />}
      health={health}
      healthTitle={st?.error}
      toggle={e && { checked: e.enabled, label: 'On', onCheckedChange: (on) => act(() => api(`/admin/extensions/${id}/enabled`, json('PUT', { enabled: on }))) }}
    >
      <div className="flex flex-col gap-3 py-2 text-sm">
        {st?.manifest?.settings_page && (
          <a className="text-primary underline" href={`/extensions/${id}/settings/page`} target="_blank" rel="noreferrer">
            Settings
          </a>
        )}
        {st?.up && st.manifest?.profile_map && <ProfileMapping id={id} />}
        {e && <ExtensionSecrets id={id} signin={!!st?.manifest?.signin?.length} />}
        {st?.up && st.manifest?.capabilities?.includes('settings') && <ExtensionSettingsForm id={id} />}
        {st?.kind === 'http' && st.up && !st.manifest?.capabilities?.includes('settings') && (
          <p className="text-muted-foreground">This extension is set up through its own environment (see its README); nothing to fill in here.</p>
        )}
        {st && !(e && !e.enabled) && !e && <ExtensionTest id={id} />}
        {e && (
          <SettingActions
            test={test}
            onTest={runTest}
            remove={{
              label: 'Remove',
              title: `Remove ${id}?`,
              description: 'Its file is deleted. Its saved data is kept, so installing it again picks up where it left off.',
              action: 'Remove',
              run: () => act(() => api(`/admin/extensions/${id}`, { method: 'DELETE' })),
            }}
          >
            {e.source !== 'upload' && (
              <Button size="sm" variant="outline" onClick={() => run(() => api<ExtensionCheck>(`/admin/extensions/${id}/check`, { method: 'POST', timeoutMs: 120_000 }))}>
                Update
              </Button>
            )}
          </SettingActions>
        )}
        {!e && st?.kind === 'http' && (
          <div className="flex flex-col gap-2">
            <p className="text-muted-foreground">
              {st.origin === 'added' ? `HTTP service at ${st.host}, added on this page.` : 'Set in MARQUEE_EXTENSIONS as an HTTP service.'}
            </p>
            {st.origin === 'added' && (
              <div>
                <LumenConfirm
                  title={`Remove ${id}?`}
                  description="The server stops using this address. The service itself keeps running."
                  action="Remove"
                  onConfirm={() => act(() => api(`/admin/extensions/${id}`, { method: 'DELETE' }))}
                >
                  <Button size="sm" variant="outline">
                    Remove…
                  </Button>
                </LumenConfirm>
              </div>
            )}
          </div>
        )}
        {(err || problem) && <p className="text-destructive text-xs">{err || problem}</p>}
        {dialogs}
      </div>
    </LumenExpandRow>
  );
}

function InstalledExtensions() {
  const q = useExtensions();
  if (q.isError) return <p className="text-destructive text-sm">{(q.error as Error).message}</p>;
  if (!q.data) return <p className="text-muted-foreground text-sm">Loading…</p>;
  const { installed, extensions } = q.data;
  const ids = [...new Set([...installed.map((e) => e.id), ...extensions.map((p) => p.id)])].sort();
  return (
    <div className="flex flex-col gap-4">
      {ids.length > 0 && (
        <LumenExpandList>
          {ids.map((id) => (
            <ExtensionRow key={id} e={installed.find((e) => e.id === id)} st={extensions.find((p) => p.id === id)} />
          ))}
        </LumenExpandList>
      )}
      <AddExtension />
    </div>
  );
}

function ExtensionsSettings() {
  return (
    <Tabs defaultValue="installed">
      <TabsList>
        <TabsTrigger value="installed">Installed</TabsTrigger>
        <TabsTrigger value="browse">Browse</TabsTrigger>
      </TabsList>
      <TabsContent value="installed" className="pt-3">
        <InstalledExtensions />
      </TabsContent>
      <TabsContent value="browse" className="pt-3">
        <BrowseExtensions />
      </TabsContent>
    </Tabs>
  );
}

export const settingsGroups: SettingsGroupDef[] = [
  {
    label: 'Marquee Server',
    sections: [
      {
        id: 'integrations',
        title: 'Integrations',
        icon: KeyRoundIcon,
        description: 'The accounts and keys the server uses. They never go to the TVs. Saving one restarts the server, which takes a few seconds.',
        content: <Integrations />,
      },
      { id: 'pictures', title: 'Scrub pictures', icon: ImagesIcon, description: 'Thumbnails for seeking. The TVs make them; the server keeps them and hands them to the next TV.', content: <PicturesSettings /> },
      { id: 'tvs', title: 'TVs', icon: TvIcon, description: 'TVs that have connected to this server.', content: <TvsSettings /> },
      { id: 'extensions', title: 'Extensions', icon: PuzzleIcon, description: 'Content sources added to Marquee. Each runs sandboxed and reaches only the hosts it lists.', content: <ExtensionsSettings /> },
      {
        id: 'alerts',
        title: 'Alerts',
        icon: BellIcon,
        description: 'Tell me when a key stops working.',
        content: <p className="text-muted-foreground text-sm">Email or ntfy, set up once. Not built yet; failures show on the Overview and in the status bar meanwhile.</p>,
      },
    ],
  },
];

