<p align="center">
  <img src="icon/preview.png" width="120" alt="Ícone do Funride v2">
</p>

<h1 align="center">Funride v2</h1>

<p align="center">
  App Android alternativo para controlar e monitorar uma moto/scooter elétrica via Bluetooth (BLE).<br>
  Bateria em %, autonomia, travar/destravar, ligar, banco, localizar, silêncio e desbloqueio por presença.
</p>

---

## Sumário

- [Telas](#telas)
- [A moto](#a-moto)
- [Feito em cima do Funride](#feito-em-cima-do-funride)
- [Funcionalidades](#funcionalidades)
- [Download](#download)
- [Compilar](#compilar)
- [Configurar a sua moto](#configurar-a-sua-moto)
- [Como funciona](#como-funciona)
- [Protocolo BLE (resumo)](#protocolo-ble-resumo)
- [Segurança](#segurança)
- [Aviso](#aviso)

---

## Telas

<!--
  Coloque os prints em docs/ e troque os caminhos abaixo.
  Ex.: docs/tela-principal.png, docs/presenca.png, docs/procurando.png
-->

| Tela principal | Desbloqueio por presença | Procurando / pareando |
|:---:|:---:|:---:|
| <img src="docs/tela-principal.png" width="230" alt="Tela principal"> | <img src="docs/presenca.png" width="230" alt="Modal de presença"> | <img src="docs/procurando.png" width="230" alt="Procurando a moto"> |

---

## A moto

<!-- Coloque a foto em docs/moto.jpg e preencha o modelo. -->

<p align="center">
  <img src="docs/moto.jpg" width="420" alt="Foto da moto">
</p>

| | |
|---|---|
| **Modelo** | _preencher_ |
| **Fabricante** | _preencher_ |
| **Bateria** | _preencher (ex.: 72 V, 20S)_ |
| **Autonomia anunciada** | _preencher_ |

---

## Feito em cima do Funride

<p>
  <!-- Logo do app oficial: coloque em docs/funride-logo.png -->
  <img src="docs/funride-logo.png" width="64" alt="Logo do Funride" align="left" style="margin-right:12px">
</p>

Este projeto foi construído **a partir do app oficial Funride**, usado com a moto. O protocolo
Bluetooth foi mapeado observando a comunicação do app oficial com a moto (log HCI do Android),
e o Funride v2 reimplementa esses comandos com uma interface nova e recursos extras.

**App oficial:** [Funride na loja](LINK_DA_LOJA_AQUI) <!-- troque pelo link da Play Store / App Store -->

<br clear="left">

> O Funride v2 é um projeto pessoal e **não tem vínculo** com o Funride nem com o fabricante da moto.

---

## Funcionalidades

**Bateria e autonomia**
- Percentual estimado e autonomia em km, calculados pela tensão entre um **mínimo** e um **máximo** configuráveis.
- Anel circular e barra de progresso com cor de estado: verde, laranja (abaixo de 50%) e vermelho (abaixo do aviso).
- Tensão de repouso (máximo de uma janela de 45 s), para a aceleração não derrubar a leitura.
- **Aviso** de recarga configurável e **vibração** (3 toques curtos) quando a notificação aparece com a bateria abaixo do aviso.

**Comandos**
- Destravar, travar, ligar, abrir o banco, localizar (buzina/pisca) e modo silencioso.
- Animação enquanto espera a resposta da moto; flash verde (ok) ou vermelho (erro).
- Estado da moto no cabeçalho: travada / destravada / ligada, tensão e silêncio.

**Desbloqueio por presença**
- Pareamento Bluetooth com a moto: ela destrava e libera a partida quando você chega perto.
- Ajuste da **distância de ativação** (0–30), lida e gravada na própria moto.
- Desativar só despareia depois que a moto confirma (evita a moto continuar destravando sozinha).

**Notificação inteligente**
- Notificação única com status, % e km.
- Com a presença ativa: aparece só **dentro da distância de ativação** e some ao se afastar.
- Sem presença: aparece enquanto a moto estiver ao alcance do Bluetooth.
- Deslizar a notificação (ou tocar em **Fechar**) encerra o app. Com a presença ativa, ela só
  some até a próxima aproximação (a conexão continua para a moto destravar quando você chegar).

**Outros**
- Pareamento automático com a moto (modo pair ao ligar a moto) e reconexão sozinha.
- Hora da moto sincronizada com o celular a cada conexão.
- Tema claro, escuro ou automático.
- Configurações avançadas: tensão mínima / aviso / máxima e autonomia com carga cheia (para ajustar conforme a bateria envelhece).

---

## Download

Para instalar, [compile](#compilar) o projeto. Um APK compilado **sem** `local.properties`
não carrega dados de nenhuma moto (cada instalação gera o próprio token) e pode ser distribuído.

<!--
  Quando houver um APK seguro para publicar (sem token fixo), coloque o link aqui:
  [⬇️ Baixar Funride v2 (debug)](LINK_DO_APK)
-->

---

## Compilar

Requisitos: Android Studio recente, JDK 17+, celular com Android 8.0+ (recursos de proximidade exigem Android 13+).

1. Clone o repositório e abra a pasta no Android Studio.
2. (Opcional) `local.properties` — ver [Configurar a sua moto](#configurar-a-sua-moto).
3. **Run 'app'** com o celular no USB, ou **Build → Build APK(s)**.
   O APK de debug sai em `app/build/outputs/apk/debug/app-debug.apk`.
4. Testes de protocolo (JVM): `./gradlew test`.

| Item | Versão |
|---|---|
| Android Gradle Plugin | 9.5.3 |
| Gradle | 9.6.0 |
| compileSdk / targetSdk | 37 / 36 |
| minSdk | 26 |

> O `targetSdk` é 36 de propósito: com 37 o Android bloqueia o `removeBond`, necessário para desparear a presença.

---

## Configurar a sua moto

Nada a configurar: igual ao app oficial, o Funride v2 funciona com **qualquer moto do mesmo modelo**.

1. Abra o app (com Bluetooth e notificações permitidos).
2. Quando ele pedir, **desligue e ligue a moto**: ela fica alguns segundos em modo pair.
3. O app encontra a moto que entrou em modo pair, lê o endereço dela no anúncio BLE e pareia
   com um **token gerado aleatoriamente nesta instalação** (salvo só no celular).

A moto aceita um dono por vez: parear pelo v2 desconecta o app oficial, e vice-versa
(depois, basta repetir o passo 2 no app que você quiser usar).

### Opcional: `local.properties` (desenvolvimento)

Para fixar a sua moto no build, preencha na raiz do projeto (arquivo fora do git):

```properties
moto.address=AA:BB:CC:DD:EE:FF   # endereço BLE da moto (modo normal)
moto.token=xxxxxxxx              # par token/extra já aceito pela moto (4 bytes hex cada)
moto.pairExtra=xxxxxxxx
```

Com isso o app já conecta sem parear e, se um dia a moto recusar o par aleatório, tenta
este par como plano B. **Nunca** publique um APK compilado com esses valores.

---

## Como funciona

| Arquivo | Responsabilidade |
|---|---|
| `MotoBle` | Conexão BLE (autoConnect), fila GATT, sessão (login → habilitar → hora), leituras de status e sinal. |
| `MotoService` | Serviço em primeiro plano (`connectedDevice`): notificação, bateria, vibração, mostrar/esconder. |
| `MotoHub` | Estado compartilhado entre serviço e tela; feedback das ações. |
| `Protocol` | Quadros e parsers do protocolo (sem Android, testável). |
| `BatteryMonitor` | Tensão de repouso, % / km e nível de alerta com histerese. |
| `BondManager` | Pareamento Bluetooth do Android para a presença. |
| `PresenceWatcher` / `MotoPresenceService` | Companion Device Manager + regra de distância (RSSI) da notificação. |
| `MainActivity` | Tela: bateria, comandos, presença e configurações. |
| `BatteryRingView` | Anel de bateria (View própria). |

**Por que o serviço não para ao se afastar:** com a presença ativa a moto **deixa de anunciar** e só
aceita conexão do celular pareado, então nenhuma busca BLE a encontra. Quem percebe a volta é uma
conexão pendente (`autoConnect`). Longe da moto o serviço só esconde a notificação e mantém essa conexão.

---

## Protocolo BLE (resumo)

Serviço `FEB0`: `FEB1` escrita · `FEB2` indicação (respostas) · `FEB3` leitura de status.
Quadro: `a7 00 <LEN 2 bytes BE> <CMD 2 bytes> <dados>`.

| Comando | Função |
|---|---|
| `10 00 <token> <extra> 03 46 52 64` | Parear (só em modo pair) |
| `10 01 <token> 00 05 28 25` | Login |
| `10 04 01 00 05 28 25` | Habilitar controle |
| `21 30 <unix 4 bytes>` | Hora — **hora local** do celular codificada como se fosse UTC |
| `10 02 XX` | Ação: 01 destravar · 02 travar · 03 ligar · 05/06 silêncio on/off · 07 banco · 08 localizar |
| `20 31 01` + `21 40 01` | Ativar desbloqueio por presença |
| `20 31 00` | Desativar desbloqueio por presença |
| `20 32` / `20 33 NN` | Ler / gravar distância de ativação (0x00–0x1e) |

Status (`FEB3`): byte 0 = estado (`&0x03`: 0 destravada, 1 travada, 2 ligada; `&0x04` silêncio),
bytes 3–4 = tensão ×10 (big-endian).

> Só envie códigos mapeados. Códigos desconhecidos (ex.: `10 02 04`) podem ter efeitos inesperados.

---

## Segurança

- O **token** dá acesso total à moto (inclusive destravar). Cada instalação gera o seu, salvo
  só no celular. Quem compila com `local.properties` embute um token fixo no APK: não publique esse APK.
- O par aleatório é deduzido dos logs (o app oficial também gera um par novo a cada pareamento);
  se a sua moto recusar, o app avisa no pareamento.
- Bugreports e logs HCI contêm o token e o endereço: não publique.

---

## Aviso

Projeto pessoal, sem garantia. Use por sua conta e risco. Comandos errados podem deixar a moto
travada ou em estado inesperado; sempre tenha a chave/app oficial à mão.
