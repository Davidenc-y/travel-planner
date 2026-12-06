# Travel Planner — AI-Powered Intelligent Travel Planning System

![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.0-green)
![Spring AI Alibaba](https://img.shields.io/badge/Spring%20AI%20Alibaba-1.1.2.0-blue)
![Next.js](https://img.shields.io/badge/Next.js-14.2.29-black)
![License](https://img.shields.io/badge/License-All%20Rights%20Reserved-red)

> A full-stack graduate project combining **Large Language Models**, **Multi-Agent Collaboration**, **Retrieval-Augmented Generation (RAG)**, and **Graph Workflow Orchestration** to deliver personalized, dynamic, and explainable travel planning.

---

## Table of Contents

1. [Project Overview](#1-project-overview)
2. [Architecture](#2-architecture)
3. [Module Breakdown](#3-module-breakdown)
4. [Core Capabilities](#4-core-capabilities)
5. [Technology Stack](#5-technology-stack)
6. [Database Design](#6-database-design)
7. [Performance & Testing](#7-performance--testing)
8. [Getting Started](#8-getting-started)
9. [Project Status](#9-project-status)

---

## 1. Project Overview

### What It Does

The system provides an intelligent travel planning assistant that:

- **Plans** multi-day itineraries via multi-agent supervisor workflow (preference analysis → attraction retrieval → route optimization → budget estimation)
- **Retrieves** real attraction data via hybrid RAG (BM25 keyword search + KNN vector search + RRF fusion + optional reranking)
- **Remembers** user preferences across sessions via session-context memory (chunked storage, heuristic consolidation, distillation)
- **Explains** its recommendations with grounding citations linking back to source attractions
- **Streams** responses via SSE for real-time interaction with interruption support

### Key Differentiators

| Capability | Implementation |
|---|---|
| Multi-agent planning | Supervisor pattern with sub-agents for preference, attraction, routing, budget |
| Hybrid retrieval | BM25 + KNN dual-path with RRF fusion, optional HyDE rewriting and LLM query expansion |
| Memory persistence | Session knowledge chunks with heuristic consolidation and LLM distillation |
| Grounding & citations | Attraction references with `[n]` markers linked to retrieved sources |
| Concurrent query coalescing | Identical concurrent searches share a single computation via in-flight registry |
| Virtual threads | Java 21 virtual threads for non-blocking request handling |
| Multi-instance HA | Nacos service discovery + Spring Cloud LoadBalancer for horizontal scaling |

---

## 2. Architecture

### System Overview

```
┌─────────────────────────────────────────────────────────────────┐
│                        Next.js Frontend                          │
│  (Chat UI / Attractions / Itinerary / Admin / Profile / Share) │
└────────────────────────────┬────────────────────────────────────┘
                             │ HTTP / SSE
┌────────────────────────────▼────────────────────────────────────┐
│                    Stream Gateway (:8083)                        │
│         (SSE tunneling, auth passthrough, rate limiting)        │
└──────────┬─────────────────────────────────────────┬────────────┘
           │                                         │
┌──────────▼──────────┐              ┌───────────────▼────────────┐
│  Planning (:8081)    │              │     Knowledge (:8082)       │
│  ┌────────────────┐  │              │  ┌────────────────────┐   │
│  │ Chat-Domain    │  │  Feign/LB    │  │ RAG Pipeline        │   │
│  │ (Supervisor    │──┼─────────────►│  │ (QU→HyDE→BM25+KNN  │   │
│  │  Multi-Agent)  │  │              │  │  →RRF→Rerank)       │   │
│  │ Memory/Pipeline│  │              │  │ ETL (MySQL→ES+     │   │
│  │ Controllers    │  │              │  │  Milvus)             │   │
│  └────────────────┘  │              │  └────────────────────┘   │
└──────────┬──────────┘              └───────────────┬────────────┘
           │                                         │
┌──────────▼─────────────────────────────────────────▼────────────┐
│                       AI Gateway (Library)                        │
│    (Model Registry, Role Routing, Circuit Breaker,               │
│     LLM Budget Guard, DashScope/OpenAI Provider Adapter)        │
└────────────────────────────┬────────────────────────────────────┘
                             │
              ┌──────────────┼──────────────┐
              ▼              ▼              ▼
        ┌──────────┐  ┌──────────┐  ┌──────────┐
        │ DashScope │  │  Milvus  │  │Elasticsearch│
        │  (LLM)    │  │ (Vector) │  │  (Search)  │
        └──────────┘  └──────────┘  └──────────┘
```

### Communication Patterns

- **Frontend → Gateway**: HTTP + SSE (Server-Sent Events for streaming chat)
- **Gateway → Planning**: HTTP passthrough with JWT auth
- **Planning → Knowledge**: Spring Cloud OpenFeign with Nacos service discovery + LoadBalancer (multi-instance)
- **Planning/Knowledge → AI Models**: AI Gateway library (in-process) with model registry and circuit breaker
- **Event Bus**: Redis pub/sub for cache invalidation, Redis Stream for writeback events
- **Configuration**: Nacos config center (namespace per environment, group per service)

---

## 3. Module Breakdown

### Backend Modules (Maven Multi-Module)

| Module | Port | Description | Key Packages |
|---|---|---|---|
| `travel-core` | — | Shared domain entities, utilities | `entity`, `guard` |
| `travel-common` | — | Cross-cutting concerns | `config`, `event`, `result`, `util`, `web` |
| `agentic-framework-gateway` | — | LLM provider abstraction (library) | `core` (registry/factory), `route` (role routing, budget guard) |
| `travel-memory` | — | Session memory management (library) | `repository`, `service` |
| `travel-chat-stream` | — | SSE streaming utilities (library) | `service` |
| `travel-chat-domain` | — | Multi-agent chat domain logic | `agent` (supervisor), `memory` (pipeline, knowledge), `cancellation` |
| `travel-knowledge` | 8082 | Knowledge & retrieval service | `rag` (strategy, service, support), `etl`, `controller` |
| `travel-planning` | 8081 | Trip planning service (main) | `service`, `controller`, `config` |
| `travel-stream-gateway` | 8083 | SSE gateway | `gateway`, `sentinel` |
| `travel-crawl` | 8087 | Data crawler (AMap + enrichment) | `crawl`, `pipeline`, `detail` |

### Frontend (Next.js 14 App Router)

| Route | Description |
|---|---|
| `/` | Landing page |
| `/login`, `/register` | Authentication |
| `/chat` | Main chat interface (SSE streaming, session management) |
| `/attractions` | Attraction browsing & search |
| `/itinerary` | Itinerary management (versions, map, export) |
| `/plan` | Trip planning interface |
| `/profile` | User profile & preferences |
| `/admin` | Admin dashboard (reliability, metrics) |
| `/share` | Shared itinerary view |

### Key Components

- **Chat**: `ChatPageContent`, `MessageBubble` (with grounding citations), `Composer` (with preference tags), `SessionList`
- **Itinerary**: `ItineraryMap` (Leaflet), `BudgetSection` (recharts pie), `ItineraryCard`, `VersionDialog`
- **Admin**: Reliability dashboard (Sentinel rules, event consumers, RAG quality metrics)

---

## 4. Core Capabilities

### 4.1 Multi-Agent Supervisor Workflow

The chat planning pipeline uses a supervisor pattern where a coordinator routes to specialized sub-agents:

1. **Preference Analysis Agent** — extracts user preferences (city, days, budget, interests)
2. **Attraction Retrieval Agent** — queries knowledge service via RAG
3. **Route Planning Agent** — generates day-by-day itinerary with time slots
4. **Budget Estimation Agent** — calculates costs (tickets, food, transport, accommodation)
5. **Quality/Critic Agent** — validates output against grounding data

The supervisor iterates until convergence or budget limits (`max-steps`, `wall-ms`, `max-tokens` per preset).

### 4.2 Hybrid RAG Pipeline

```
User Query
    │
    ▼
Query Understanding (QU)
    ├── Intent classification (city, type, budget, keywords)
    └── LRU cache (256 entries)
    │
    ▼ (if HyDE enabled)
HyDE Rewriting
    └── LLM generates hypothetical answer → vector query text
    └── LRU cache
    │
    ▼
Dual-Path Retrieval (parallel)
    ├── BM25: Elasticsearch full-text search
    └── KNN: Milvus vector search (HNSW, ef-query=64)
    └── Per-path timeout (4s)
    │
    ▼
RRF Fusion
    └── Reciprocal Rank Fusion merges results
    │
    ▼ (if enabled)
Reranking
    └── DashScope GTE reranker with confidence thresholds
    │
    ▼
Results + Grounding Citations
```

**Performance optimizations**:
- **Query coalescing**: Concurrent identical queries share one computation via in-flight `CompletableFuture` registry
- **Query result cache**: TTL-based result cache (60s default, LRU 256)
- **Query vector cache**: Embedding vector LRU cache (avoids re-embedding identical queries)
- **Embedding semaphore**: Concurrency limit (default 8) with fail-open to BM25-only on overflow

### 4.3 Session Memory

- **Chunked storage**: Conversation history stored as typed chunks (`itinerary_day`, `preference`, `fact`) in Milvus + ES
- **Consolidation**: Heuristic deduplication of similar chunks (light model judgment)
- **Distillation**: LLM-generated semantic summaries and entity extraction stored with `distill:` prefix
- **Persistence**: `t_consolidation_ledger` table for cross-restart durability (fail-open dual-write)

### 4.4 Observability & Guard Rails

| Mechanism | Description |
|---|---|
| LLM Budget Guard | Daily/hourly token limits (3M/600K default) with Redis shared accounting |
| Model Circuit Breaker | Per-model failure detection with half-open recovery |
| Sentinel Flow Rules | Per-endpoint QPS limits with warm-up, concurrent thread limits for chat |
| Agent Trace | Full request tracing to `t_agent_trace` (model, tokens, latency, grounding) |
| RagRoutingMetrics | Micrometer counters for QU cache, embedding cache, dispatch routing, degradation |
| Admin Dashboard | `/admin/reliability` exposes consumer status, RAG quality, gray release snapshot |

### 4.5 High Availability

- **Multi-instance**: Nacos service discovery + Spring Cloud LoadBalancer (verified dual-instance with automatic failover)
- **Graceful degradation**: RAG fails → BM25-only; embedding fails → lexical search; LLM fails → circuit breaker opens
- **Self-recovery**: Under extreme load, guards trigger timeout/degradation → system recovers in 12-40 seconds without restart
- **Thin-city precheck**: Cities with insufficient corpus data (<10 attractions) get template response (zero LLM cost) instead of empty graph runs

---

## 5. Technology Stack

### Backend

| Technology | Version | Purpose |
|---|---|---|
| Java | 21 (Virtual Threads) | Runtime with Loom lightweight concurrency |
| Spring Boot | 3.5.0 | Application framework |
| Spring AI Alibaba | 1.1.2.0 | LLM integration framework |
| Spring Cloud | 2025.0.0.0 | Microservice toolchain (OpenFeign, LoadBalancer) |
| Nacos | 2.x | Service discovery + configuration center |
| Sentinel | 1.8.9 | Rate limiting + circuit breaking |
| MySQL | 8.0 | Primary relational database |
| Elasticsearch | 7.17 | Full-text search (BM25) |
| Milvus | 2.3 | Vector database (HNSW) |
| Redis | 7.x | Caching, event bus, shared counters |
| RabbitMQ | 3.x | Message queue (optional, eventbus=redis default) |
| MyBatis-Plus | 3.5 | ORM with pagination |
| DashScope | — | LLM provider (qwen series) |

### Frontend

| Technology | Version | Purpose |
|---|---|---|
| Next.js | 14.2.29 | React framework (App Router) |
| React | 18 | UI library |
| Tailwind CSS | 3 | Styling |
| Leaflet | — | Interactive maps |
| recharts | — | Charts (budget pie) |
| markmap-view | — | Mind map visualization |
| Vitest | — | Unit testing |

### Infrastructure

| Technology | Purpose |
|---|---|
| Docker | MySQL, ES, Milvus, Redis, RabbitMQ, Nacos, MinIO |
| Git | Version control |
| Maven | Build tool (multi-module reactor) |

---

## 6. Database Design

### Core Tables (20 tables)

| Table | Purpose |
|---|---|
| `t_user` | User accounts |
| `t_chat_session` | Chat sessions |
| `t_chat_message` | Chat messages |
| `t_chat_message_idem` | Idempotency keys for message dedup |
| `t_attraction` | Attraction data (2,732 records, 46% with descriptions) |
| `t_itinerary` | Generated itineraries |
| `t_itinerary_version` | Itinerary version history |
| `t_itinerary_task_snapshot` | Task snapshots for resume |
| `t_travel_profile` | User travel preferences |
| `t_user_behavior_profile` | Behavioral analytics |
| `t_user_profile_slot` | Profile version slots |
| `t_user_model_usage` | Model usage tracking |
| `t_agent_trace` | Full request traces (model, tokens, latency, grounding) |
| `t_system_config` | System configuration |
| `t_etl_outbox` | ETL change tracking for ES/Milvus sync |
| `t_consolidation_ledger` | Memory consolidation persistence |
| `t_attraction_visit` | Visit tracking |
| `graph_node` | Knowledge graph nodes (88 nodes, archived) |
| `graph_edge` | Knowledge graph edges (109 edges, archived) |

### Search Indices

| Store | Index/Collection | Purpose |
|---|---|---|
| Elasticsearch | `attraction_index` | BM25 full-text search (2,732 docs) |
| Elasticsearch | `session_context` | Session memory chunks |
| Milvus | `attraction_vectors` | KNN vector search (HNSW, L2, dim=1536) |
| Milvus | `session_context` | Session memory vectors |

---

## 7. Performance & Testing

### Test Coverage

| Suite | Count | Status |
|---|---|---|
| Backend reactor tests | 1,468 | All pass (0 failures, 0 errors) |
| Frontend Vitest | 291 | All pass |
| TypeScript strict | — | Zero errors |
| Production build | — | 88.1 kB shared JS |

### Comprehensive Real-Environment Testing

| Category | Tests | Result |
|---|---|---|
| Correct execution | Login, search, session, streaming chat, admin | All pass |
| Boundary execution | Empty query, invalid params, long input, non-existent resources | All pass (graceful 400) |
| Extreme environment | 5 concurrent searches, 10 rapid health checks, full planning round | **All pass** (10/10) |
| Error execution | Invalid token, 404, malformed JSON, auth failures | All pass |

### Performance Metrics

| Metric | Value |
|---|---|
| Hot search latency (cached) | ~2ms median |
| Cold search latency | ~2.4s p50, ~4.5s p90 (QU LLM path) |
| Chat streaming round | 7-45s (depends on itinerary complexity) |
| Concurrent search handling | 5+ simultaneous without degradation |
| Self-recovery after extreme load | 12-40 seconds |
| Token budget enforcement | 3M daily / 600K hourly (Redis shared) |

### Data Corpus

| Metric | Value |
|---|---|
| Total attractions | 2,732 |
| With descriptions | 1,258 (46.0%) |
| Cities covered | 18+ (QU cities) |
| Knowledge graph | 88 nodes / 109 edges (archived, pending 70% coverage) |
| Data sources | AMap POI + Tavily web enrichment + manual entry |

---

## 8. Getting Started

### Prerequisites

- Java 21, Maven 3.9+
- Node.js 18+, npm
- Docker (for middleware: MySQL, ES, Milvus, Redis, Nacos)

### Infrastructure Setup

```bash
# Start middleware via Docker Compose
docker-compose up -d

# Initialize database schema
mysql -u root -p < scripts/init_mysql.sql

# Initialize Elasticsearch indices
bash scripts/init_elasticsearch.sh

# Initialize Milvus collections
python scripts/init_milvus.py
```

### Backend Build & Run

```bash
# Build all modules
mvn clean install -DskipTests

# Start services (order matters)
java -jar travel-knowledge/target/travel-knowledge-1.0-SNAPSHOT.jar
java -jar travel-planning/target/travel-planning-1.0-SNAPSHOT.jar
java -jar travel-stream-gateway/target/travel-stream-gateway-1.0-SNAPSHOT.jar
```

### Frontend

```bash
cd travel-frontend/next-app
npm install
npm run dev        # development
npm run build      # production
```

### Environment Variables

| Variable | Description | Required |
|---|---|---|
| `DASHSCOPE_API_KEY` | DashScope LLM API key | Yes |
| `AMAP_WEB_API_KEY` | AMap Web API key (maps, crawling) | Yes |
| `TAVILY_API_KEY` | Tavily search API key (enrichment) | Optional |
| `JWT_SECRET` | JWT signing secret | Yes |
| `NACOS_ADDR` | Nacos server address | Production |
| `MYSQL_HOST` / `REDIS_HOST` | Middleware hosts | Production |

---

## 9. Project Status

### Current Version: v2.0.7.38

### Development Milestones

| Version | Key Deliverables |
|---|---|
| v1.x | Core functionality: auth, chat, RAG, itinerary, frontend |
| v2.0.0 | Modular architecture (11 Maven modules), microservices split |
| v2.0.1-v2.0.4 | Memory system, RAG enhancements, GraphRAG experiment, frontend map/dashboard |
| v2.0.5 | Structural improvements, LLM budget guard, virtual threads |
| v2.0.6 | Module independence, chat streaming convergence, package reorganization |
| v2.0.7.1-v2.0.7.10 | RAG quality (Hit@5 0.8125), TTFT optimization, webflux retirement |
| v2.0.7.11-v2.0.7.20 | Tavily quota management, GraphRAG archive (coverage prerequisite) |
| v2.0.7.21-v2.0.7.31 | Multi-agent robustness, HA multi-instance, Sentinel governance, corpus expansion |
| v2.0.7.32-v2.0.7.38 | Embedding optimization, concurrent search coalescing, GM-5 resolution, 10/10 test score |

### Quality Summary

- **1,468 backend tests** + **291 frontend tests** = zero failures
- **10/10 comprehensive real-environment test** (correct/boundary/extreme/error)
- **Zero TODO/FIXME** in production code
- **TypeScript strict mode** with zero errors

### Known Limitations & Future Work

| Item | Status |
|---|---|
| Description coverage (46% → 70% target) | Blocked by Tavily API quota; resume when available |
| GraphRAG decision gate | Waiting for 70% coverage prerequisite |
| Knowledge service under extreme concurrent load | Mitigated (self-recovers 12-40s); full resolution requires architectural change |

---

## 9. Framework Modules Guide (agentic-framework-*)

Eleven reusable middleware modules ("project-internal middleware" — like Redis or RabbitMQ, they only know interfaces and configuration, never "travel"). Business services are thin assembly layers on top.

| Module | Contents |
|---|---|
| agentic-framework-core | AgenticNamespace / NamespaceBridge / AgenticExecutors & ExecutorRegistry / LlmCallRunner / guard mechanics |
| agentic-framework-cache | RedisResultCache / TtlJitter / RedisKeyRegistry ({ns} templated keyspace) |
| agentic-framework-lock | LockPort (NoOp/Setnx/Redisson) / @AgenticLock / AgenticLockAspect |
| agentic-framework-stream | StreamingPipeline / SSE adapter / Streamable HTTP (POST/GET/DELETE) / turn cancellation |
| agentic-framework-rag | Retrieval/quality/web-search mechanics + Retriever/GatePolicy SPI + RetrievedDoc base class |
| agentic-framework-etl | Outbox entity / invalidation contract (ns-derived channel) + EtlChannel SPI |
| agentic-framework-trace | AgentTraceCollector / TraceGateway / TraceStore SPI (mysql/log) |
| agentic-framework-workflow | React base / supervisor executors / cancellation state machine / tracing |
| agentic-framework-memory | Short-term memory mechanics + MemorySlot SPI |
| agentic-framework-gateway | LLM provider abstraction / role routing + RoutingStrategy SPI / budget guard |
| agentic-framework-structquery | Text-to-SQL plan pipeline (spec/compile/validate/exec core; business-literal-free neutrality) |
| agentic-framework-structquery-spring | structquery Spring wiring (auto-configuration + properties bridge) |

structquery 开闸分级与回退键 `travel.structquery.nl.mode`（off→shadow→enforce 分步下发）

Architecture guard: `bash ci/arch-check.sh` (E-60 zero-business-import + **E-66 zero `com.travel.*` package prefix in framework mains** + E-64 dependency matrix + **E-67 SPI activation report**; wired into CI before backend build).

### New business onboarding in three steps

1. **Add the dependency** (managed by the root pom):

```xml
<dependency>
    <groupId>com.agentic</groupId>
    <artifactId>agentic-framework-cache</artifactId>
</dependency>
```

2. **Implement the SPI** for extension points (Retriever / EtlChannel / WorkflowNode / MemorySlot) — plain `@Component`, picked up by your service's component scan. Live references in this repo:

```java
// Retriever — production refs: NaiveRagStrategy("bm25") / HybridRagStrategy("hybrid");
// collected by RagDispatcher via Spring Map injection (key=beanName) then re-keyed by
// name() (default = segment()) into the business index — E-72 two-step (BG-6)
@Component
public class MyRetriever implements Retriever {
    public String segment() { return "my-segment"; }        // business key (name() defaults to this)
    public List<RetrievedDoc> retrieve(RagQuery query, int topK) { return List.of(); }
}

// WorkflowNode — production refs: the four ReAct agents (attraction_filter / preference_analysis /
// route_arrangement / budget_estimation); collected by TravelSupervisorAgent via Spring Map
// injection (key=beanName) re-keyed by name() into the orchestration registry — E-72 (BG-8)
@Component
public class MyNode implements WorkflowNode {
    public String name() { return "my_node"; }
    public ReactAgent agent() { return /* your ReactAgent */; }
}

// EtlChannel — production refs: ReindexEtlChannel("es-milvus-reindex", order 0) /
// CacheInvalidateEtlChannel("cache-invalidate", order 10); collected by EtlChangeEventConsumer
// via Spring Map injection (key=beanName) re-keyed by name(); still applied in order() — E-72 (BG-7)
@Component
public class MyChannel implements EtlChannel {
    public String name() { return "my-channel"; }
    public ChannelResult apply(ChangeBatch batch) { return new ChannelResult(true, 0, "noop"); }
}

// MemorySlot — production ref: BehaviorProfileServiceImpl ("profile.behavior");
// collected by DefaultMemoryFacade via Spring Map injection (key=beanName) re-keyed by
// slotName() — E-72 two-step (BG-9)
@Component
public class MySlot implements MemorySlot {
    public String slotName() { return "my.slot"; }
    public SlotSchema schema() { return new SlotSchema(Map.of("payload", "object"), 1); }
    public String read(long userId) { return "{}"; }
    public void write(long userId, String payload) { }
}

// RoutingStrategy — production ref: RoleRoutingStrategy ("role"); collected by GatewayAutoConfig
// via Spring Map injection re-keyed by name() — E-72 (BI-4)
@Component
public class MyRoutingStrategy implements RoutingStrategy {
    public String name() { return "my-routing"; }
    public String route(ModelRoutingContext ctx) { return "main"; }
    public String fallback() { return "main"; }
}
```

3. **Write configuration** — framework switches default to current behavior (`agentic.<name>.enabled`, default `true`); override per environment as needed. Legacy `travel.*` keys keep working through the **NamespaceBridge** (BL-2: startup-time projection `travel.*` -> `agentic.*`, evaluated before `@ConditionalOnProperty`); all framework reads are single-read `${agentic.X:default}`. New deployments should use `agentic.*` directly (type-safe + IDE hints via `additional-spring-configuration-metadata.json` in each module, legacy keys carry deprecation hints). Do not mix both at the same decision point.

#### Namespace derivation and key-domain isolation (BL series, E-96~E-99)

Your business namespace is derived once at startup, before any conditional evaluates:

1. explicit `agentic.namespace` in yml/env wins;
2. else the second segment of your `@SpringBootApplication` package (`com.warehouse.app` -> `warehouse`);
3. else `spring.application.name` minus its tail segment; else `app`.

The bridge then projects every `<ns>.*` legacy key onto `agentic.*` (with segment rewrites like `travel.llm.*` -> `agentic.memory.llm.*`), so the same framework binary serves a different domain with zero code change — a `warehouse` deployment gets `warehouse:*` Redis keys (`AgenticNamespace.prefix()`), its own ETL invalidation channel, and its own lock key prefix. Config keys in yml may stay in either form; `agentic.*` is canonical, legacy is bridged.

Mechanism precedent: this bridge follows Spring's own early-configuration family —
`EnvironmentPostProcessor` (in-repo precedent: `ChatDomainConfigEnvironmentPostProcessor`,
which loads shared yml via spring.factories but cannot see the main class) versus our
`ApplicationContextInitializer` + `BeanDefinitionRegistryPostProcessor(PriorityOrdered,
HIGHEST_PRECEDENCE)`, which is the only form that both sees the `@SpringBootApplication`
package for derivation and projects keys before `@ConditionalOnProperty` evaluation.
Projection is a startup-time snapshot: dynamic config refresh (e.g. Nacos) does not rebuild
it — refreshed keys must be `agentic.*` explicit or take effect after restart.

Redis keyspace notes: all 23 `RedisKeyRegistry` entries are `{ns}`-templated and expanded at read time, including the former bare literals `ai:budget:*` / `chat:interrupt:*` / `chat:breakpoint:*` / `chat:supledger:*` / `refresh_token:*`. Consumer prefixes resolve through the same namespace, so a non-default deployment cannot share these counters, cancellation markers, resume state, or refresh tokens with another business. Upgrading a deployment that still has the old bare keys resets its shared budget counters and invalidates existing refresh tokens (users must sign in again); no automatic key migration is performed.

#### Properties inventory (agentic.* — BG series, E-71)

| Module | Keys (defaults) |
|---|---|
| agentic.cache | `enabled=true`, `ttl-jitter-percent=20` (declarative mirror of TtlJitter constant) |
| agentic.async | `enabled=true`, `health-detail-limit=20` |
| agentic.lock | `enabled=true`, `health-probe-key=agentic:health:lock`, `setnx.enabled=true`, `redisson.enabled=true` (BL-2a conditional keys) |
| agentic.stream | `enabled=true`, `timeout-ms=330000`, `keepalive-ms=15000`, `chunk-max-chars=16` (mirror legacy `travel.chat.stream.*`) |
| agentic.rag | `enabled=true`, `quality-enabled=false`, `query-understanding-enabled=true`, `planning-expansion-enabled=false` (top-knob facade over three legacy classes, kept intact) |
| agentic.etl | `enabled=true`, `scan-enabled=false`, `scan-batch-size=500`, `scan-interval-ms=86400000` (mirror `travel.etl.change-scan.*`) |
| agentic.workflow | `enabled=true`, `trace-enabled=true`, `trace-store=mysql`, `trace-buffer-size=1024` (mirror `travel.trace.*`) |
| agentic.memory | `enabled=true`, `shortterm-enabled=true`, `max-turns=10`, `history-max-tokens=2000` (mirror `travel.memory.shortterm.*`), `memory.llm.background-max-concurrent=2`, `memory.llm.acquire-timeout-ms=5000` (BL-2 single-read; legacy `travel.llm.*` bridged with segment rewrite) |
| agentic.trace | `enabled=true`, `store=mysql`, `buffer-size=1024`, `flush-interval-ms=1000`, `batch-size=50` (BL-2b binding face; mirror `travel.trace.*`) |
| agentic.gateway | `enabled=true` (module switch); `ai.models.main=qwen-max`, `ai.models.light=qwen-turbo`, `ai.timeout.seconds=120`, `ai.model-circuit.*`, `ai.budget.*` (BL-2a single-read family over `travel.ai.*`) |

#### New-deployment guide: write `agentic.*` directly (BR-5, 2026-10-14)

New deployments should declare framework switches in the `agentic.*` form only — canonical,
single-read (`${agentic.x:default}`), type-safe with IDE hints via each module's
`additional-spring-configuration-metadata.json`. Legacy `travel.*` keys keep working through
the **NamespaceBridge** startup projection (BL-2), so existing yml needs no migration; do not
mix both forms at the same decision point (an explicit `agentic.*` value always wins over the
bridged projection of a legacy key).

Dual-format comparison (same effect — pick one form and stick to it per deployment):

| Intent | Canonical (new deployments) | Legacy (bridged, existing yml) |
|---|---|---|
| Cache on/off + jitter | `agentic.cache.enabled: true`, `agentic.cache.ttl-jitter-percent: 20` | `travel.cache.enabled: true`, `travel.cache.ttl-jitter-percent: 20` |
| Stream pipeline | `agentic.stream.enabled: true`, `agentic.stream.timeout-ms: 330000` | `travel.chat.stream.enabled: true`, `travel.chat.stream.timeout-ms: 330000` |
| Lock family | `agentic.lock.enabled: true`, `agentic.lock.setnx.enabled: true` | `travel.lock.enabled: true`, `travel.lock.setnx.enabled: true` |
| RAG knobs | `agentic.rag.quality-enabled: false` | `travel.rag.quality-enabled: false` |
| ETL change scan | `agentic.etl.scan-enabled: true`, `agentic.etl.scan-batch-size: 500` | `travel.etl.change-scan.enabled: true`, `travel.etl.change-scan.batch-size: 500` (exact-key rewrite pair) |
| Trace | `agentic.trace.enabled: true`, `agentic.trace.store: mysql` | `travel.trace.enabled: true`, `travel.trace.store: mysql` |
| LLM governor | `agentic.memory.llm.background-max-concurrent: 2` | `travel.llm.background-max-concurrent: 2` (segment rewrite) |
| Model registry | `agentic.ai.models.main` | `travel.ai.models.main` |

Assembly face (BR-5 convergence): services discover framework components via
**class-anchored `scanBasePackageClasses`** (Marker classes — compile failure instead of
silent bean loss on package renames), e.g. `com.travel.common.CommonMarker` +
`com.agentic.framework.rag.FrameworkRagMarker`, while `@Bean`-only families register
exclusively through `META-INF/spring/...AutoConfiguration.imports`. Only the rag module
keeps component scanning (11 `@Component` service SPIs need a model context;
strong-registering them from AutoConfiguration would break model-less applications).

#### Legacy dual-track terminal state (BO series, E-103)

E-103 closes the BG-era transitional "do-not-delete" redline (红线⑬) in three stages
(migrate -> deprecate+registration single-ization -> delete under zero-injection +
zero-registration dual verification). Terminal state after BO-2b:

- **Deleted** (legacy classes): `ChatStreamProperties` (stream), `TraceProperties` (trace),
  `WebSearchProperties` (rag), `EtlChangeScanProperties` (etl). Their `travel.*` keys keep
  working via NamespaceBridge projection; `travel.etl.change-scan.*` is carried by three
  exact-key rewrite rules (`enabled/batch-size/interval-ms` -> `scan-enabled/scan-batch-size/
  scan-interval-ms`, the R6 semantic-mapping heterogeneous-name pair).
- **Ledgered, not deleted** (framework-internal consumers still in place — deletion is a
  future E-103 cycle after they migrate): `ModelProperties` (gateway; consumed by
  `ModelRegistry`/`ChatModelFactory` @Bean wiring) and `ChatCancellationPubSubProperties`
  (workflow; consumed by `RedisTurnCancellationBroadcaster`/`TurnCancellationSubscriber`/
  `ChatCancellationPubSubConfig`). Both remain `travel.*`-prefixed and bridge-covered.

Each module's AutoConfiguration is guarded by a composite annotation (`@ConditionalOnAgentic<Name>`:
classpath marker + `agentic.<name>.enabled`, `matchIfMissing=true`) and registers its Properties via
`@EnableConfigurationProperties`; health probes live in nested configs registered only when actuator
is on the classpath. Arch gates: `bash ci/arch-check.sh` now FAILs on E-71 (missing `agentic.*`
Properties) and E-73 (unguarded AutoConfiguration `@Bean` methods) — BG-10.

#### HealthIndicator integration (BG series)

Eight probes, one per module, all registered through nested configurations gated on actuator presence
(`@ConditionalOnClass(HealthIndicator)`) and `@ConditionalOnMissingBean`:

| Indicator | Probe | Absent-dependency behavior |
|---|---|---|
| AgenticCacheHealthIndicator | Redis PING (no key counting, plan revision) | `unknown` when no StringRedisTemplate bean |
| AgenticAsyncHealthIndicator | ExecutorRegistry snapshot, detail capped by `agentic.async.health-detail-limit` | always UP (in-memory) |
| AgenticLockHealthIndicator | one acquire-release cycle through the primary LockPort | `unknown` when no LockPort bean |
| AgenticStreamHealthIndicator | transport-parameter sanity (`timeout > keepalive`) + echo | config-state only (knowledge selective-assembly constraint) |
| AgenticRagHealthIndicator | ES HLRC ping (simplified) + Milvus `not-probed` disclosure (no client in framework classpath) | `unknown` when no RestHighLevelClient bean |
| AgenticEtlHealthIndicator | scan-channel parameter state (scan disabled = legal steady state) | config-state only (channel executors stay business-side) |
| AgenticWorkflowHealthIndicator | trace store validity (mysql/log) + positive buffer | config-state only (trace executors host-scanned) |
| AgenticMemoryHealthIndicator | SessionStorePort read-only lookup (zero-write probe) | `unknown` when no SessionStorePort bean |

### Overriding framework beans

Default beans registered by the framework AutoConfigurations carry `@ConditionalOnMissingBean`
(RedisAutoConfiguration semantics, E-68): declare your own bean of the same type and the framework
backing off is automatic. Example — replace the default lock port:

```java
@Bean
public NoOpLockPort noOpLockPort() { return new MyCustomLockPort(); } // framework's backstops off
```

Registration channels: substantive modules register via `@Bean` (async / lock / memory) or
`@EnableConfigurationProperties` (rag / etl / workflow); constraint-disclosed modules keep
component-scan registration documented in their AutoConfiguration Javadoc
(cache has no container beans / stream = knowledge service-package hard constraint /
ai-gateway = BE-4 no-double-registration ruling).

### MemorySlot SPI — consumption adjudication (BS-5)

**Verdict: dormant port with explicit reservation** (assembly-active, zero read paths).

| Face | Status |
|---|---|
| SPI contract | `agentic-framework-memory/core/MemorySlot` — `slotName()/schema()/read()/write()` (BE-10b: framework owns mechanics, business declares schema) |
| Sole implementor | `travel-memory` `BehaviorProfileServiceImpl` (`slotName="profile.behavior"`) — its live traffic flows via the `BehaviorProfileService` interface, **not** the slot channel |
| Sole collection point | `DefaultMemoryFacade` constructor: Spring `Map<String,MemorySlot>` injection re-keyed by `slotName()` (duplicate slot names warn, first wins) |
| Read paths | **Zero** — the re-keyed `memorySlots` field is never read after construction (grep-verified) |

Ruling: the slot infrastructure is **not dead code** (wiring + re-key + warn branch all execute at startup) and **must not be deleted** while unconsumed — it is reserved infrastructure awaiting the first slot consumer. Future readers should consume `DefaultMemoryFacade.memorySlots` (or expose it through the `MemoryFacade` port) rather than re-scanning beans. Re-adjudicate if the reservation stays unclaimed after the framework-neutralization axis closes.

### Cross-service Feign contract: SearchResultDTO (BS-6a/6d)

The knowledge→planning retrieval contract is now strongly typed. `search()` returns
`R<List<SearchResultDTO>>` across the whole chain (`KnowledgeClient` / `KnowledgeDiscoveryClient` /
`KnowledgeSearchPort` / fallback / selector adapter); the DTO is an 18-key frozen record
(`docId/title/snippet/score/lowConfidence/hardLowConfidence/city/type/ticketPrice/freeEntry/openHours/rating/duration/recommendedDuration/dataSource/cost/reason/conflictNote`
— contains `title`, **not** `name`; `name` is a middle-layer conversion product).

| Aspect | Ruling |
|---|---|
| Typed | `search()` only. The two session-context methods keep `List<Map<String,Object>>` — they return **chunk schema** (`seq/content/createdAt/type`), a different shape; typing them as SearchResultDTO would be a modeling error |
| Middle layer | `KnowledgeRetrievalServiceImpl` converts DTO→local Map (title→name mapping preserved) — the ~20 downstream Map consumers are untouched |
| Direct consumers touched | 1 file (the middle layer); `AttractionFilterAgent` needed zero code change |
| Phantom keys | `duration/cost/reason` are in the frozen set but the server never sends them (always null, `NON_NULL` omits them) |
| BOM | `agentic-bom` (packaging=pom) declares all 11 framework coordinates with `${project.version}` — import-side version alignment, zero runtime change |

### Remaining audit adjudications (BS-6d, evaluation-only — no implementation)

1. **ChatServiceImpl 1039 lines** (re-verified 2026-10-14): BH-13 extracted only the stream-preparation
   slice; the orchestration core remains. Split options (turn orchestration / history composition /
   tool dispatch) exist but the change surface exceeds batch capacity — deferred to a future batch,
   documented here to prevent re-discovery.
2. **Framework configuration surface (G-BS8)**: framework behavior is tuned via `agentic.*` keys with
   Java defaults + the NamespaceBridge projection; the README config tables are the canonical tuning
   surface. The "externally tunable surface = 0" reading from the audit is rejected: keys exist, they
   are simply namespaced — library self-containment and tunability coexist.
3. **crawl R mirror (G-BS9)**: `travel-crawl` intentionally ships its own `com.travel.crawl.common.R`
   — the crawler is framework-free by design (independently publishable); the cost is a duplicated
   result envelope, accepted and documented rather than "fixed".

Axis status: the framework-neutralization line spans **15 batches (BE~BS)**; BS closes the
independent-audit findings (6 of 9 adjudicated false-positive at annotation/consumer level, the rest
implemented or documented above) — see the BS audit log for the per-batch line table.

### Terminal declaration — framework-neutralization axis (BS-8, second + independent-audit-confirmed)

**BE~BS, fifteen batches: code surface + assembly surface + configuration surface + test surface —
all grade A, terminal.** Confirmed by a prior-free independent audit (9 findings: 4 implemented,
2 disclosed-as-evaluations, 1 dialectically resolved, and 6 adjudicated false-positive once checked
at annotation/consumer level — three-layer verification: independent scan + annotation-level grep +
consumer-face stratification). Gate evidence at closure: full-reactor clean install 1623/0F/0E/3skip
(incl. `agentic-bom`), vitest 296/296, arch-check all green (E-1~E-108), live-fire deferred to the
audit window per the BS-6c handover checklist. **Any further batch-level work on this axis requires

### BT series — three-way audit clearance (BE~BT line extends to sixteen; BT-10 reconciliation, 2026-10-16)

**BE~BT, sixteen batches.** BT (v2.0.9.16, pending squash) is a special-clearance batch for the
three-way independent audit leftover pool (12 items P0~P3): 10 closed, 2 dialectically rejected as
active adjudications (thin-module aggregation -> no runtime aggregate; workflow->gateway/trace
layering -> upstream-contract duplication). Highlights: prefix-leak terminal cleanup with the E-109
guard landing in arch-check; subagent business names purged from framework defaults (E-110);
configuration-processor metadata live on 10 framework poms; MinIO/Amap credentials env-only
(crawl plaintext key removed, value staged for .env); 25 Properties classes validated with
enforcement tests (R5 caliber); travel-core dissolved into travel-common (with a hard lesson: a
changed dependency graph must be CLEAN-built downstream before calling it green — incremental
installs masked a broken graph for two rounds); RAG indirect-injection defense completed to three
layers (L1 write-path fail-closed + L2 assembly-time never-ADD + L3 existing user gate); memory
test surface +10 cases; WebSearchProviderRegistry unified onto providerName() self-keying
(E-72 two-step re-key, facade-cycle form disclosure). Gates: A/B/C all green — final clean install
1667/0F/0E/3skip + vitest 296/296 + arch-check full set incl E-109/E-110; live-fire handed to the
audit window. **The BS-8 "axis closed" declaration stands — BT is the audit-leftover clearance
batch, not a reopening of the neutralization axis.**
a mandatory re-briefing (方案 §〇 retrospective) first** — the axis is closed, not "available".

### Pending architecture clauses (BK-10 ledger)

1. **Cross-module `@ConditionalOnBean` / `@ConditionalOnMissingBean`** MUST declare
   `@AutoConfiguration(before = ... / after = ...)` ordering — counters the BJ-audit1
   failure class (bean consolidation without ordering broke downstream boot).
2. **GuardChain extraction trigger**: the moment a third guard joins a call chain,
   extract a GuardChain — guards compose through one funnel throat, not ad-hoc
   sequences (funnel-intent architecture).
3. **`Chat*` naming exemption basis**: Spring AI official vocabulary (ChatModel /
   ChatClient / ChatOptions) — the `Chat*` prefix inside `com.agentic.*` is exempt
   from the business-prefix ban; all other business prefixes (Itinerary / Attraction /
   Trip / Travel / Destination) are banned by the **E-94** guard in `ci/arch-check.sh`.




---

## 10. Package Structure Conventions (BH-10)

- **业务模块（travel-*）**：根包（如 `com.travel.planning`）直放类仅限 `Application`/`Marker`/`package-info`（E-77）；根包下最多二级包（E-76）；单包 ≤15 类（E-78）。
- **框架模块（agentic-framework-*）**：根包下最多三级包（如 `com.agentic.framework.stream.service.executor`）；stream 模块示范形态：root 仅 Marker+AutoConfiguration，`core/`（SPI+事件+管道）、`config/`（Properties+HealthIndicator+条件注解）、`service/{executor,cancellation}/`。
- **守卫**：`ci/arch-check.sh` 扩展⑧硬门 E-76/E-78 + E-77（业务侧）；E-80 冗余口径=静态工具方法且方法体实质同源（SPI 实现与委托薄壳不计数）。
- **查询构造**：行程查询统一 `ItineraryQueryWrapper.itinerary().userId(..).build()`（列名单源，旧直构路径保留）。
- **方案编写约定（R9 元判例，BM-7 落档）**：新增批次/专项实施方案的"§五 兼容性矩阵"节**必含批内文件竞争矩阵**（文件×触碰单元×时序三列）——BK-R25/BL-R11/BM-R8 三次靠复审补做的模板级修复固化；无矩阵节的方案视为未完稿，复审轮不再补做。
- **注释规范（E-102，BM-4 沉淀）**：源文件 UTF-8 单一编码——乱码判定=配对序列命中+合法 CJK 零共存双条件（含 × 乘号等符号的健康文件勿误报）；同元素单 javadoc（双 doc 合一保信息全集）；注释替换行尾/缩进逐位保真（R6）；乱码修复优先字节级逆变换（纯 latin-1 可整文件逆变换；**0x85→NEL→LF 字节丢失变体不可逆**，走历史恢复或按职责新写）；静态分析注释面须 text-block（三引号）感知，配平终审=编译器；恢复禁整文件 checkout（R10），仅注释块替换。
- **装配注册纪律（E-107，BS-7 定版）**：`AutoConfiguration.imports` 登记类须为**活装配**（具备 @Bean 活面或 @EnableConfigurationProperties 活注册），不得为零 @Bean 死壳、不得携陈旧 @Deprecated 注解或"待删除"叙述——BS-7 实锚：10 个 .imports 全登记类零死注册；FrameworkEtlAutoConfiguration/TraceAutoConfiguration 两处"待删除"陈旧叙述系 BO-2b 迁移中间态遗留（曾误导独立审计死注册判读），已订正为活装配定版叙述。
- **独立审计纪律（E-108，BS-7 落档）**：每五批做一次**无先验独立审计**（提示词禁含"预期/已达标/验证"等预设词）。独立审计≠真值——BS 批实证 6 处假阳性（本源=R1 读 javadoc 推注解行为），**三层验证缺一不可：独立无先验扫描 + 注解级 grep 实锚（^@Annotation）+ 消费面分层（直接/中间层/下游）**。审计发现未经三层验证不得直接进入实施序列（BS-1/BS-4②/BS-6a/BS-7② 四次半途证伪即成本佐证）。
- **configuration-metadata 官方形态（BM-2 对标 Spring 官方）**：`META-INF/additional-spring-configuration-metadata.json` 弃用键一律官方 deprecation 形态 `{"name": "...", "deprecation": {"reason": "...", "replacement": "agentic.*"}}`，replacement 须指向 json 在案键；新增 `agentic.*` 键条目与产生代码的单元同落（R6 联动）；travel.* 旧键仅存 deprecation 形态（E-101），活描述条目=守卫 ⑬ 门违规。
- **策略收集统一与解层评估（BT-9，2026-10-15）**：WebSearchProviderRegistry 弃类型硬编码注入点
  （ObjectProvider<Tavily>/ObjectProvider<Mcp>）→`ObjectProvider<WebSearchPort>` 统一收集+`providerName()` 自报名 re-key
  （E-72 两步；同名保留先到；新增搜索源零改注册表）。**形态披露：Map 直注不可行**——WebSearchFacade(@Primary)
  实现 Port 且注入 Registry，Map 直注=构造期自引用环；故惰性收录（首次 search 触发）+按类型豁免门面（门面=出口非源）。
  **辩证不实施：workflow→gateway/trace 解层**——拦截器族实现的是 Spring AI Alibaba Advisor 上游契约，
  抽自有 SPI=对上游的重复包装（零收益+双份维护面）；评估留存，无实施。
- **模块粒度裁决（BT-6，2026-10-15）**：travel-core 退役——MergeRules/SourceConfidence/CityNames 三数据常量类并入 travel-common
  （包名随迁 `com.travel.core.*`→`com.travel.common.{data,util}.*`，模块/依赖/根 pom 三面清零，12 消费文件 FQCN 跟改零编译断）。
  **辩证不采纳：cache/etl/memory 三薄模块聚合为 agentic-framework-runtime**——三模块各有独立 SPI+Properties+HealthIndicator 活面，
  聚合=版本耦合+可选依赖复杂化；薄≠错误（Spring 生态 spring-boot-starter-logging 同型先例：数类独立发布即合格模块）。禁建 runtime 聚合模块。
- **死类双零扫描（BM-6）**：`ci/arch-check.sh` ⑭ 门报告态——零引用判定=Java 引用（主树+测试树）+资源 FQCN 联查双零（R7）；容器注册注解（@Component 族宿主扫描锚）与字符串注册面（factories/.imports/XML）豁免；候选类只报告不删除（删除属 BH-8 独立决策面）。

## 11. 配置形态矩阵（CE-B3）

三服务配置的三种运行形态与键归属。`application-local.yml` 为 gitignore 本地态（永不提交）；占位符模板见各服务 `application-local.example.yml`（可 commit，占位符键与 `.env` 一一对应）。

| 键组 | jar default+.env 形态 | IDE local 形态 | Nacos 形态（生产） |
|---|---|---|---|
| MYSQL/REDIS/ES/MILVUS/MINIO 主机与凭据 | `.env` | application-local.yml | Nacos travel-*.yaml 灌配 |
| JWT_SECRET | `.env`（必填，缺失=启动 fail-fast） | application-local.yml | Nacos / 环境变量 |
| TRAVEL_INTERNAL_TOKEN | `.env`（缺失=服务间内部调用 40101 拒绝） | application-local.yml | Nacos / 环境变量 |
| 行为键（RAG 质量/灰度/限流/ETL 等） | application*.yml committed 面 | application-chat.yml 单源 + local yml 覆盖 | Nacos travel-*.yaml 优先 |

**镜像键清单（local yml 与 .env 必须同值，任一侧改动两处同步）**：

| 镜像键 | .env 键 | local yml 落点 |
|---|---|---|
| JWT_SECRET | `JWT_SECRET` | `jwt.secret`（三服务同值） |
| TRAVEL_INTERNAL_TOKEN | `TRAVEL_INTERNAL_TOKEN` | `travel.internal.token`（planning/knowledge 同值） |
| MySQL 四件 | `MYSQL_HOST/MYSQL_PORT/MYSQL_USER/MYSQL_PASSWORD` | `spring.datasource.url/username/password` |
| Redis | `REDIS_HOST/REDIS_PORT` | `spring.data.redis.host/port` |
| Elasticsearch | `ES_HOST/ES_PORT` | `spring.elasticsearch.uris` |
| Milvus | `MILVUS_HOST/MILVUS_PORT` | `milvus.host/port`（仅 knowledge） |
| MinIO | `MINIO_HOST/MINIO_PORT/MINIO_ACCESS_KEY/MINIO_SECRET_KEY` | `travel.minio.endpoint/access-key/secret-key` |

**冒烟唯一入口声明**：`restart.sh` 为本地冒烟起停唯一入口（环境装载=allexport 判例；勿散起 `java -jar` 以免凭据面漂移）。

## 12. New Business 15-Minute Onboarding (CN-F7)

> CN-F7 一页接入手册：从零到 boot 冒烟通过的最短路径。前置=JDK 21 + Maven + Docker（MySQL/Redis/ES/Milvus）。

### ① Namespace（三态派生，单键）

```yaml
agentic:
  namespace: mybiz        # 键域前缀（缺省 travel；Redis 键/ES 索引/Milvus collection 全量随 ns）
```

框架侧自动派生：`AgenticNamespace.resolve(env)`；业务侧旧键经 NamespaceBridge 投影（零改动兼容）。

### ② 按需实现契约接口（plain @Component，组件扫描拾取）

| 契约 | 模块 | 用途 | 生产参考实现 |
|---|---|---|---|
| Retriever | rag | 检索策略段 | NaiveRagStrategy / HybridRagStrategy |
| EtlChannel | etl | ETL 通道 | CacheInvalidateEtlChannel |
| WorkflowNode | workflow | ReAct 节点 | 四 ReAct agents |
| MemorySlot | memory | 记忆槽位 | （SPI 面） |
| TraceStore | trace | 轨迹存储 | mysql/log 两态 |
| EventBusPort | etl | 事件总线 | RedisStreamEventBus（+rabbit 面 E5） |
| RoutingStrategy | gateway | 模型路由 | RoleRoutingStrategy（CN-H2 单实现裁定：生产唯一实现，防推测面漂移） |
| ReadOnlyDataSourceProvider | structquery | 只读数据源 | knowledge ReadonlyDataSourceConfig |

完整 24 种契约清单见 `ci/arch-check.sh` E-67 SPI 活化度报告输出。

### ③ agentic.* 键（@ConfigurationProperties 声明面，@Value 桥接面）

- 前缀纪律（E-71）：框架侧一律 `agentic.<module>.*`（`prefix = "..."` 等号带空格形态）
- 必填防线：`travel.common.prod-required-keys` / `agentic.common.prod-required-keys`（双键桥=存量部署兼容；prod profile fail-fast，CK-E3）
- 开关回退：`*.enabled=false` 一键回退=铁律 7

### ④ META-INF/services（错误码映射）

业务错误码若需跨服务透传映射，在 `src/main/resources/META-INF/services/` 注册映射器（错误码单一归属面，CK-B3 无重用纪律）。

### ⑤ Marker 类（SPI 活化度报告锚）

空 marker 类（如 `public class MyRagMarker {}`）放对应模块包下——`ci/arch-check.sh` E-67 SPI 活化度报告按 marker 计数（BM 系判据：SPI 有生产实现即活）。

### ⑥ prod-required-keys 声明

prod profile 启动前置自声明（EnvironmentPostProcessor fail-fast，CK-E3）：

```yaml
travel:
  common:
    prod-required-keys: MY_DB_HOST,MY_API_KEY
```

### 冒烟

`bash scripts/restart.sh`（本地冒烟唯一入口；allexport 环境装载）→ 服务健康端点 200 → 完成。


## License

All Rights Reserved
