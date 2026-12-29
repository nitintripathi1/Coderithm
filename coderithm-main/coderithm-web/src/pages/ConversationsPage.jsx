import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { Bot, FileCode2, History, Loader2, MessageSquare } from 'lucide-react';
import { ragApi, repoApi } from '../api/endpoints';
import { formatApiError } from '../api/client';
import CodeSnippetPreview from '../components/CodeSnippetPreview';
import MarkdownRenderer from '../components/MarkdownRenderer';

export default function ConversationsPage() {
  const { id: routeRepoId } = useParams();
  const [repos, setRepos] = useState([]);
  const [selectedRepoId, setSelectedRepoId] = useState(routeRepoId || '');
  const [conversations, setConversations] = useState([]);
  const [selectedConversation, setSelectedConversation] = useState(null);
  const [loadingList, setLoadingList] = useState(false);
  const [loadingDetail, setLoadingDetail] = useState(false);
  const [previewSnippet, setPreviewSnippet] = useState(null);
  const [snippetLoading, setSnippetLoading] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    repoApi
      .list()
      .then((list) => {
        setRepos(list);
        if (!routeRepoId && list.length > 0 && !selectedRepoId) {
          setSelectedRepoId(list[0].id);
        }
      })
      .catch((err) => setError(formatApiError(err, 'Failed to load repositories')));
  }, [routeRepoId, selectedRepoId]);

  useEffect(() => {
    if (!selectedRepoId) {
      return;
    }
    setLoadingList(true);
    setSelectedConversation(null);
    ragApi
      .listConversations(selectedRepoId)
      .then((list) => {
        setConversations(list);
        if (list.length > 0) {
          loadDetail(selectedRepoId, list[0].id);
        }
      })
      .catch((err) => setError(formatApiError(err, 'Failed to load conversations')))
      .finally(() => setLoadingList(false));
  }, [selectedRepoId]);

  const loadDetail = async (repoId, conversationId) => {
    setLoadingDetail(true);
    setPreviewSnippet(null);
    try {
      const detail = await ragApi.getConversation(repoId, conversationId);
      setSelectedConversation(detail);
    } catch (err) {
      setError(formatApiError(err, 'Failed to load conversation messages'));
    } finally {
      setLoadingDetail(false);
    }
  };

  const handleCitationClick = async (citation) => {
    setSnippetLoading(true);
    try {
      const chunk = await ragApi.getChunk(selectedRepoId, citation.chunkId);
      setPreviewSnippet(chunk);
    } catch (err) {
      setError(formatApiError(err, 'Failed to fetch source snippet'));
    } finally {
      setSnippetLoading(false);
    }
  };

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-white flex items-center gap-2">
            <History className="h-5 w-5 text-cyan-400" />
            Conversation History
          </h1>
          <p className="text-xs text-slate-400">
            Browse persisted PostgreSQL Q&amp;A threads, inspect resolved citations, or resume in AI Chat.
          </p>
        </div>

        <select
          value={selectedRepoId}
          onChange={(e) => setSelectedRepoId(e.target.value)}
          className="rounded-lg bg-slate-900 border border-slate-800 px-3 py-2 text-xs text-white focus:outline-none focus:border-cyan-500"
        >
          <option value="">Select repository...</option>
          {repos.map((r) => (
            <option key={r.id} value={r.id}>
              {r.name}
            </option>
          ))}
        </select>
      </div>

      {error && (
        <div className="rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-3 text-xs text-rose-200">
          {error}
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        <div className="lg:col-span-4 rounded-xl border border-slate-800 bg-slate-900/60 p-3 space-y-2 max-h-[38rem] overflow-y-auto">
          {loadingList ? (
            <div className="p-4 text-xs text-slate-400 flex items-center gap-2">
              <Loader2 className="h-4 w-4 animate-spin text-cyan-400" /> Loading threads...
            </div>
          ) : conversations.length === 0 ? (
            <p className="p-4 text-xs text-slate-500">No conversations recorded for this repository yet.</p>
          ) : (
            conversations.map((conv) => (
              <button
                key={conv.id}
                type="button"
                onClick={() => loadDetail(selectedRepoId, conv.id)}
                className={`w-full text-left rounded-lg p-3 border transition-colors ${
                  selectedConversation?.id === conv.id
                    ? 'bg-cyan-500/10 border-cyan-500/40 text-white'
                    : 'bg-slate-950/70 border-slate-800 text-slate-300 hover:border-slate-700'
                }`}
              >
                <div className="flex items-center gap-2 text-xs font-semibold truncate">
                  <MessageSquare className="h-3.5 w-3.5 text-cyan-400 shrink-0" />
                  <span className="truncate">{conv.title}</span>
                </div>
                <div className="text-[11px] text-slate-500 mt-1">
                  Updated {new Date(conv.updatedAt).toLocaleString()}
                </div>
              </button>
            ))
          )}
        </div>

        <div className="lg:col-span-8 space-y-4">
          {loadingDetail ? (
            <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-8 text-xs text-slate-400 flex items-center gap-2">
              <Loader2 className="h-4 w-4 animate-spin text-cyan-400" /> Loading conversation...
            </div>
          ) : selectedConversation ? (
            <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5 space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800 pb-3">
                <div>
                  <h2 className="text-base font-semibold text-white">{selectedConversation.title}</h2>
                  <p className="text-[11px] font-mono text-slate-500">
                    ID: {selectedConversation.id}
                  </p>
                </div>
                <Link
                  to={`/repos/${selectedRepoId}/chat?conversationId=${selectedConversation.id}`}
                  className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-cyan-500 hover:bg-cyan-400 text-slate-950 text-xs font-semibold"
                >
                  <Bot className="h-3.5 w-3.5" />
                  Resume in Chat
                </Link>
              </div>

              <div className="space-y-3 max-h-[28rem] overflow-y-auto pr-1">
                {selectedConversation.messages.map((msg) => (
                  <div
                    key={msg.id}
                    className={`rounded-xl p-3.5 space-y-2 ${
                      msg.role === 'USER'
                        ? 'bg-slate-800/70 border border-slate-700'
                        : 'bg-slate-950 border border-slate-800'
                    }`}
                  >
                    <div className="text-[11px] font-semibold text-slate-400">{msg.role}</div>
                    {msg.role === 'USER' ? (
                      <p className="text-sm text-slate-100">{msg.content}</p>
                    ) : (
                      <>
                        <MarkdownRenderer content={msg.content} />
                        {msg.citations?.length > 0 && (
                          <div className="pt-2 border-t border-slate-800 flex flex-wrap gap-1.5">
                            {msg.citations.map((cit, idx) => (
                              <button
                                key={`${cit.chunkId}-${idx}`}
                                type="button"
                                onClick={() => handleCitationClick(cit)}
                                className="inline-flex items-center gap-1 px-2 py-1 rounded bg-cyan-500/10 hover:bg-cyan-500/20 border border-cyan-500/25 text-[11px] font-mono text-cyan-300"
                              >
                                <FileCode2 className="h-3 w-3" />
                                {cit.filePath}:{cit.startLine}-{cit.endLine}
                              </button>
                            ))}
                          </div>
                        )}
                      </>
                    )}
                  </div>
                ))}
              </div>
            </div>
          ) : (
            <div className="rounded-xl border border-dashed border-slate-800 p-10 text-center text-xs text-slate-500">
              Select a conversation to view full turn history and clickable code citations.
            </div>
          )}

          <CodeSnippetPreview
            snippet={previewSnippet}
            loading={snippetLoading}
            onClose={() => setPreviewSnippet(null)}
          />
        </div>
      </div>
    </div>
  );
}
