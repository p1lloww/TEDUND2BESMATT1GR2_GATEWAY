# SCEA — gateway (API Gateway)

Parte da 2ª unidade do TED de Arquitetura de Software (UCSal, GR2): o SCEA (Sistema de Controle de Espaços
Acadêmicos) passa de monólito modular a microsserviços com composição por orquestração. Visão geral, portas e
os outros repositórios: [TEDUND2BESMATT1GR2_ORCHESTRATOR](https://github.com/p1lloww/TEDUND2BESMATT1GR2_ORCHESTRATOR).

> **Subir o sistema inteiro** (os 8 projetos, a infraestrutura e o front, com um comando): veja o
> [guia de execução](https://github.com/p1lloww/TEDUND2BESMATT1GR2_ORCHESTRATOR/blob/main/docs/GUIA_EXECUCAO.md).

É a **única porta** do front-end para o sistema. Fica na porta **8080**, com os **mesmos caminhos do
monólito**, então o front da 1ª unidade funciona sem nenhuma mudança: o proxy dele tira o `/api` e manda
para `localhost:8080`.

```
 front :4200 ──/api/...──▶ proxy do Angular ──▶ gateway :8080 ──(Eureka: onde está?)──▶ serviço
```

## Rotas

Avaliadas na ordem: primeiro o bloqueio, depois as sagas, depois por prefixo. Caminho fora da lista → 404.

| Ordem | Caminho | Vai para |
|---|---|---|
| 1 | `/internal/**` | **404**, nunca repassa (rotas só entre serviços) |
| 2 | `POST /professors`, `PUT /professors/{id}`, `PATCH /professors/{id}/deactivate`, `PATCH /software-requests/{id}/install` | `orchestrator` (sagas: mexem em dois serviços) |
| 3 | `/institutions`, `/academic-centers`, `/courses`, `/shifts`, `/professors`, `/academic-reports` | `academic-service` |
| 3 | `/auth`, `/accounts` | `identity-service` |
| 3 | `/spaces`, `/computer-types` | `spaces-service` |
| 3 | `/reservations`, `/software-requests`, `/my-requests`, `/request-reports` | `requests-service` |
| 3 | `/audit-logs` | `audit-service` |

Um serviço fora do ar responde **503**.

## Token (INF-03)

Antes de repassar, o gateway confere o token de toda rota que não é pública:

```
rota pública (POST /auth/login, /auth/password, /auth/password/forgot) ou preflight ──▶ passa sem token
sem "Authorization: Bearer"                                    ──▶ 401
assinatura HS256, validade e emissor "scea" (aqui, sem rede)   ── falha ──▶ 401
GET lb://identity-service/internal/tokens/current (mesmo token) ── 401 (logout, perfil retirado,
                                                                    conta inativa) ──▶ 401
                                                                ── fora do ar ──▶ 503
                                                                ── 200 ──▶ repassa, com o token intacto
```

Os 401 e 503 saem no mesmo JSON de erro dos serviços. O `SCEA_JWT_SECRET` é o mesmo de todos os serviços. O CORS do monólito (origem do front, `SCEA_FRONT_ORIGIN`) fica só
aqui; os serviços não mandam cabeçalho de CORS. O log mostra cada decisão, por exemplo:

```
GET /institutions ──route 'academic' (lb://academic-service)──▶ http://localhost:8081/institutions
```

## Front da 1ª unidade (FRO-01)

O front Angular da 1ª unidade (`TEDUND1BESMATT1GR2_FRONT`, arquivado) roda **sem nenhuma mudança**: o
`proxy.conf.json` dele já manda `/api` para `http://localhost:8080` tirando o prefixo, e este gateway responde nos
mesmos caminhos do monólito.

```bash
# no TEDUND2BESMATT1GR2_ORCHESTRATOR: sobe os 8 serviços, a infraestrutura e o ng serve
scripts/start.sh --front        # http://localhost:4200
```

Verificado em 28/11/2026 com o sistema inteiro no ar, pelo Chrome headless:

- **Fluxo principal com os 3 perfis** (roteiro da 1ª unidade): administrador cadastra docentes pela saga (convite no
  Mailpit), atribui o perfil Colaborador; os docentes definem a senha pelo link; o colaborador cadastra o laboratório;
  o usuário consulta os espaços e reserva; o colaborador aprova; o usuário confirma a liberação; o administrador vê
  a auditoria. 18 de 18 passos, sem erro no console.
- **Software:** aprovar, reprovar e **concluir a instalação** pela tela (saga ORQ-05: requests → spaces → requests),
  com o software no inventário do laboratório.
- **Varredura:** 37 telas (administrador; colaborador e usuário; sem login), cada uma aberta e, nos relatórios,
  gerada, sem nenhuma resposta 4xx/5xx do `/api`, sem alerta de erro e sem acesso negado indevido.

## Rodar

Requer Java 21. O [discovery](https://github.com/p1lloww/TEDUND2BESMATT1GR2_DISCOVERY) precisa estar no ar.

```bash
cp .env.example .env
./mvnw spring-boot:run
curl localhost:8080/actuator/health
```

## Testes

```bash
./mvnw test
```

Sem Eureka e sem os serviços de verdade: cada serviço é um servidor HTTP falso que responde o próprio nome, e
os endereços vêm de uma lista fixa (`spring.cloud.discovery.client.simple`). Conferem cada rota, as sagas
antes das rotas genéricas, o bloqueio de `/internal`, o 404 de caminho desconhecido, o 503 de serviço fora do
ar, o token e o corpo chegando intactos e o CORS; e a conferência do token (rotas públicas, token ausente,
forjado, vencido, de outro emissor e revogado, identity fora do ar).

## Versões

Spring Boot 4.1.3, Spring Cloud 2025.1.5 (Gateway Server WebFlux), Java 21.
