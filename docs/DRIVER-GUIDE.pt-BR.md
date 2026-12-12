# Drive Assist: guia para motoristas

[English](DRIVER-GUIDE.md) · **Português (Brasil)**

O Drive Assist acrescenta à central do Geely EX2 / Geometry E o painel que
faltava: atalhos de climatização, um histórico de verdade de viagens e recargas,
mapas de viagem, informações úteis e conexões opcionais com serviços que você já
usa — tudo em um lugar.

Este guia é sobre usar o app. Protocolos, identificadores do veículo e as
evidências da pesquisa estão na
[biblioteca técnica](README.md#technical-library).

## Seu painel para o dia a dia

![Painel de conforto do Drive Assist](screenshots/comfort-dashboard-live.png)

A tela inicial foi feita para uso rápido enquanto você dirige:

- o número grande é a temperatura externa;
- a régua de conforto pede ar mais frio ou mais quente em um toque, em vez de
  ajustar ventilador, temperatura e A/C um a um. Ela tem 10 marcas para
  resfriar e 5 para aquecer. Cada toque vai para a próxima marca e muda uma
  coisa pequena, então o ventilador nunca dá um salto. O primeiro toque é
  sempre a marca mais suave, e uma marca faz a mesma coisa em qualquer clima.
  Para ir longe de uma vez, toque na barra: toque em uma marca, ou deslize o
  dedo pela barra e solte. Com o clima desligado, a barra mostra as 10 marcas
  de resfriar;
- você também pode deslizar três dedos para ajustar o clima, sem procurar um
  botão. Veja [Gestos com os dedos](#gestos-com-os-dedos);
- botões grandes fazem resfriar, aquecer, recirculação e abrir um vão nos vidros;
- você escolhe o que fazem os botões abaixo de resfriar e aquecer, até três:
  veja **Botões do cartão Clima** em [Gestos com os dedos](#gestos-com-os-dedos);
- com o CarPlay ou o Android Auto conectado, um botão de celular aparece na
  barra esquerda. Toque nele para ir à tela do celular. Ele não aparece no
  Modo Valet;
- durante a recarga, um cartão de recarga fica no lugar do cartão Estacionado.
  Ele mostra o tempo carregando, o tempo até 100%, o nível da bateria, a energia
  colocada e a potência. Toque no cartão, durante ou depois da recarga, para abrir
  a página da recarga: potência, temperaturas e bateria % na mesma linha do
  tempo (passe o dedo nos gráficos para ler cada valor), os números, o local no
  mapa, AC ou DC e o tempo em 100%. Toque no custo (tem um lápis) para
  informar o preço. Depois da recarga, o cartão fica até você informar o
  preço (zero também); aí ele fecha. O **✕** fecha na hora, e ele também fecha
  quando o carro sai do P. O preço ainda pode ser informado em
  Estatísticas de recarga. Uma recarga que fica plugada termina 10 minutos
  depois de a bateria chegar a 100%. O fim dela é a hora em que chegou a
  100%. Não testado no carro;
- cartões opcionais mostram o portão da garagem, um painel enviado pelo Home
  Assistant, ou o que o celular toca pelo carro.

Os botões são grandes e a maior parte da tela fica calma, para a informação útil
ser lida de longe.

## O carro lembra das suas preferências

![Modo de condução e regeneração](screenshots/settings-overview-live.png)

O Drive Assist lembra o modo de condução e o nível de regeneração em que o
carro está — seja ajustado na tela do próprio carro, no Drive Assist ou no
botão de ciclo de regeneração — e os reaplica em P quando o carro liga, para
que sobrevivam a cada desligamento. Impulsos temporários (Turbo e a alternância
de regeneração forte) continuam temporários. O silenciamento do AVAS e o AEB
são controlados explicitamente pelo Drive Assist (desligar o AEB na tela do
carro continua temporário; desligá-lo no Drive Assist mantém desligado ao
reiniciar).

Os ajustes ficam em **Config**: Portas, Climatização, Modo de condução, Elementos
(o que aparece na tela inicial), Aparência (temas, dia/noite automático e **Lado
do motorista**: Esquerdo ou Direito, detectado do carro ao iniciar pela primeira
vez e alterável a qualquer momento — levando barras laterais, colunas de
cartões, telas divididas, painel flutuante e arte para o lado do motorista em
carros com volante à direita, mantendo o conteúdo dos cartões da esquerda para
a direita), Gestos e Sistema.

Os ajustes do veículo são aplicados pelo pequeno auxiliar **ModeHelper**,
instalado junto com o Drive Assist. O painel e o auxiliar privilegiado ficam
separados, por segurança e confiabilidade.

## Entenda cada dia, não só o hodômetro

![Estatísticas de condução](screenshots/daily-statistics-live.png)

As **Estatísticas de condução** transformam os dados brutos do carro em um
diário:

- distância, tempo dirigindo, velocidade em movimento e número de viagens;
- a bateria em porcentagem: quanto você usou, o nível mínimo e máximo, o que
  as recargas colocaram e a temperatura externa (a da bateria também, com um
  dongle OBD2);
- **Energia por uso**: para onde foi a energia de uma viagem — condução,
  climatização e outros — e quanto a regeneração devolveu (medido pelo CAN).
  Numa viagem em descida que terminou com mais bateria, aparece **Para a
  bateria**, e a eficiência fica abaixo de zero;
- eficiência por faixa de velocidade, em Wh/km;
- subida, descida e o saldo de altitude do dia;
- uma linha do tempo de viagens e recargas, com o tempo parado entre elas;
- um **ano de dias**: cada dia colorido pela distância, com visão de semana, mês
  e ano.

Uma viagem aparece nas estatísticas assim que você engata o P. Se voltar a
dirigir em até 75 s, continua a mesma viagem. Não testado no carro.

Toque em uma viagem terminada (em P) para ver a **rota** em um mapa do
OpenStreetMap, colorida pela velocidade. O mapa precisa de internet na primeira
vez que um lugar aparece; depois fica guardado no carro, então uma viagem que
termina na garagem ainda mostra o mapa. Abaixo da rota está o relevo da viagem, e
os números dela, com o **hodômetro** no início e no fim.

**Notas da viagem.** Junto dos números da viagem há duas notas de 0 a 100,
medidas pelo sensor de movimento da central. **Condução** é o quanto a condução
foi suave: freadas fortes, arrancadas, curvas fechadas e o uso da regeneração
para reduzir. **Piso** é o quanto o piso estava ruim. Uma linha abaixo conta os
eventos, o mapa marca cada pancada forte e o **(i)** explica as notas. Viagens
gravadas antes de as notas existirem, e viagens com menos de 20 segundos em
movimento, não têm nota.

**Cores da rota.** A rota e o gráfico de altura são coloridos pela velocidade.
Numa viagem com dados do piso, toque na legenda de cores abaixo do gráfico de
altura para colorir pela **nota de piso**; toque de novo para a velocidade. Com
a nota de piso, cada trecho tem a cor da sua própria nota, do verde (liso) ao
vermelho (ruim, ou uma pancada forte); cinza é um trecho que o sensor de
movimento não mediu. A escolha vale para as próximas viagens que você abrir.

Toque no mapa ao lado das sessões para ver **todas as rotas em uma imagem**,
do dia, semana, mês ou ano que você está vendo. As rotas
são gravadas em **Config → Sistema** (ligado por padrão) e ficam no carro. Dá
para exportar como **GPX** (um arquivo por dia) e a lista como **CSV**, para um
pen drive ou para o celular. Cada viagem, na tela e no CSV, traz o hodômetro no
início e no fim, pronto para um app de despesas.

**Juntar e dividir viagens.** Uma parada curta corta um trajeto em duas
viagens. Para ver o trajeto inteiro como uma só, toque no ícone de **corrente**
no cartão Sessões e depois na primeira e na última viagem. Tudo o que fica entre
elas fica azul: as outras viagens, as paradas e qualquer recarga no caminho.
Toque em **Juntar**. O cartão juntado mostra "2 viagens" (ou mais) e lista as
paradas e recargas dentro dele. Para cortar uma viagem em duas, abra a viagem e
toque em **Dividir**. O primeiro lugar onde você colocou em P já vem
escolhido; **‹** e **›** passam pelos outros (ou arraste no gráfico de altura).
Confira as duas viagens novas à direita e toque em **Dividir aqui**. Uma viagem sem nenhuma parada em P no meio não tem
Dividir. **Desfazer junção** e **Desfazer divisão** na tela da viagem voltam as
viagens como foram gravadas: nada é apagado. O gráfico de altura marca cada
pedágio com uma linha; ao dividir, marca também cada parada em P. Os arquivos CSV e GPX mantêm as
viagens como foram gravadas.

**Gravações da dashcam de uma viagem.** O mapa da tela da viagem marca com um anel cada gravação
de evento, gravação guardada e gravação iniciada à mão, no lugar onde o carro estava quando ela
começou. Toque em um anel para assistir. Com gravação contínua, toque no gráfico de altura em um
ponto e depois em **Ver gravação**: o vídeo abre naquele momento.

Se o carro foi emprestado em modo **Valet**, toque no cartão dele para uma tela
de detalhe: um mapa de cada trecho, uma linha do tempo, os clipes da dashcam
daquele período e os números (trechos, tempo em movimento e parado, distância,
velocidade e potência máximas, bateria e temperatura). Ela também traz as notas
de condução e de piso; toque em uma pancada para abrir o clipe da dashcam
daquele momento.

## Diário do carro: manutenção, custos e incidentes

O **Diário do carro** (o terceiro ícone na tela de estatísticas) guarda o que
você faz no carro e quanto custa:

- **Registros**: pneus, revisão e fluidos, elétrica, estética e carroceria,
  taxas e seguro, acessórios, estacionamento, pedágio e multas. Cada registro
  leva data, hodômetro (preenchido pela data), custo e nota.
- **Próxima manutenção**: cada item com agenda mostra quando vence, por
  distância, por tempo, ou os dois. Os intervalos ficam em **Config →
  Manutenção**: mude com as setas, toque no valor para digitar qualquer número,
  e adicione uma agenda a um item que não tem. Uma linha alterada mostra um
  ícone para voltar ao padrão.
  Informe a **data de retirada** em **Meu carro** (e o hodômetro naquele dia,
  para um usado): a primeira revisão passa a contar os 12 meses a partir dela.
- **Adiado**: quando a oficina olha uma peça que está vencendo e diz para
  esperar, adicione um registro daquele item e escolha **Adiado**, com o
  hodômetro (ou o dia) até quando esperar. O item volta a vencer naquele ponto;
  não conta como trocado.
- **Custo total**: quanto o carro custou no período escolhido, em quatro
  grupos. Toque no cartão para ver em dinheiro, por km ou em porcentagem.
- **Saúde das baterias**: a bateria principal (o estado de saúde precisa de um
  dongle OBD2) e um gráfico de 60 dias da bateria 12 V em repouso. Leituras
  feitas enquanto o carro acorda ou logo após uma recarga aparecem em outra
  cor e não contam contra a bateria.
- **Impactos**: o sensor de movimento do carro anota uma pancada forte durante
  a condução e estima de que lado ela veio (Frente, Traseira, Esquerda, Direita
  ou Embaixo). Em P, o diário pergunta se você quer guardar. Um impacto
  guardado tem o lugar no mapa e, em carro com dashcam, um clipe recortado com
  legendas de velocidade e hora. Ajuste a sensibilidade, ou desligue, em
  **Config → Dashcam** (ou **Config → Manutenção** em carros sem câmeras 360).
- **Multas**: digite a hora do auto de infração e o diário acha o lugar na rota
  gravada daquele dia.
- **Exportar**: o diário em CSV, com os clipes, para um pen drive ou para o
  celular.

O diário fica no carro e faz parte do backup.

## Recargas e custo

![Estatísticas de recarga](screenshots/charging-statistics-live.png)

As **Estatísticas de recarga** guardam cada recarga — energia, tempo, variação da
bateria, potência média e o hodômetro ao conectar. Toque em uma recarga (em P) para adicionar ou corrigir
o preço; uma recarga gratuita pode ser salva como zero, e isso continua diferente
de uma recarga sem preço informado. Para trocar o símbolo da moeda (R$ por
padrão), vá em Config → Elementos → Localização. Há visão de mês e ano, um cartão de
temperatura da bateria e um mapa dos lugares onde você recarrega.

Um cartão de **saúde da bateria** mostra os kWh por recarga, as horas que a
bateria passou abaixo de 10% e 20%, e — com um dongle OBD2 — a saúde da bateria.
Sem o dongle, a tela de recarga ainda mostra a temperatura externa durante a
recarga.

## Pedágios e estacionamento

Ligue **Detectar pedágios via OpenStreetMap** em **Config → Integrações →
OpenStreetMap** (desligado de fábrica). O carro passa a marcar cada praça de pedágio e
pórtico Free Flow por onde passa. Ele baixa os pedágios de áreas largas
(cerca de 55 km), nunca a sua rota, com as vias onde eles ficam. Um
pedágio conta só no sentido da sua via, e só com o carro nessa via: uma
cabine de alça ao lado da rodovia não é cobrada de quem segue na
rodovia. Depois desta atualização, o carro baixa cada área de novo uma
vez, na primeira vez em que estiver parado com internet.

A mesma chave também baixa os limites de velocidade das vias principais
dessas áreas, do OpenStreetMap, e o carro calcula o limite de onde está.

**Limite de velocidade no painel** (mesmo cartão, desligado de fábrica,
aparece só com a chave dos pedágios ligada) mostra esse limite atrás do
volante, no lugar onde o painel mostra o nome da música, por exemplo
**60 km/h**, com o nome (ou número) da via onde o painel mostra o
artista, sem o tipo de via na frente ("Rua da Consolação" aparece como
"Consolação"). Aparece só dirigindo (fora do P), com música tocando que o
cartão Música conhece, e com um limite conhecido. A cada música nova o
carro volta a mostrar o nome da música; o limite volta em até 5 segundos.
Sem limite, ou no P, o nome da música volta. Depois de 10 segundos sem
GPS (um túnel) o limite some. Se o Drive Assist for atualizado ou parar
com o limite na tela, o limite fica até a próxima música ou até o Drive
Assist voltar a rodar.

- **Na tela da viagem**, cada pedágio é um pino no mapa e uma marca no
  gráfico de altura. Toque num pedágio para informar o preço. Deixe
  **Lembrar valor para esta praça** ligado, e as próximas viagens por ela
  já levam esse preço.
- **Um pedágio que faltou**: toque no gráfico de altura onde estava o
  pedágio e depois em **+ Pedágio que faltou**. Escolha praça ou Free Flow e
  digite o preço. As próximas viagens no mesmo sentido já o encontram.
- **Estacionamento**: na página de estatísticas, toque numa linha
  **Estacionado** para digitar quanto custou aquela parada. Escolha
  **Estacionamento** ou **Rua** e, se quiser, dê um nome ao local. Na próxima
  vez que parar ali, o nome e os últimos preços já aparecem como botões de um
  toque. Paradas de 15 minutos ou mais mostram um discreto **+ R$**.
  Quando o lugar do carro é conhecido e os mapas do OpenStreetMap estão
  ligados, a janela mostra onde o carro ficou.
- **Filtro Estacionamento**: ao lado de Viagens e Recargas, **Estacionamento**
  mostra só as paradas (de 15 minutos ou mais, ou com preço) e o Manobrista.
  Cada botão de filtro mostra quantos há.
- **No cartão Estacionado** da tela inicial, toque em **+ R$** para digitar o
  preço logo depois de pagar no caixa.
- **Manobrista**: o cartão e a tela do Manobrista têm um **Custo** para
  informar. Ao encerrar o Manobrista em P num lugar onde você já pagou
  manobrista antes, o preço pede só um toque.
- A tela da viagem mostra o **estacionamento na chegada** e os **pedágios +
  estacionamento** da viagem. O **custo de propriedade** do Diário do carro
  conta pedágios e estacionamento no grupo da estrada.

No celular (**Acesso pelo celular**), **Pedágios e estacionamento** lista as
praças e os custos de estacionamento para editar com o teclado do celular, e
baixa os dois em CSV.

## Traga seus serviços

São opcionais. O Drive Assist funciona como painel sem nenhum deles. Configure em
**Config → Integrações**, que mostra o status de cada um (conectado, precisa de
configuração, ou falhando).

### Home Assistant

Conecte seu próprio servidor Home Assistant para ver bateria, autonomia,
localização, recarga, climatização e mais em casa. O Home Assistant também pode
enviar um painel para o carro — a espera de uma balsa, a imagem da campainha — e
fazer aparecer um botão de portão quando o carro chega em casa. Os dados do
veículo vão só para o servidor que você define. Veja o
[guia do Home Assistant](HOME-ASSISTANT.md).

### A Better Routeplanner

O Drive Assist pode enviar bateria e posição ao vivo para o ABRP, para o
planejamento de viagens longas acompanhar o que o carro faz agora. Um dongle OBD2
Bluetooth opcional dá dados de bateria mais finos. Veja o [guia do ABRP](ABRP.md).

### DriveSync (seu próprio servidor)

Totalmente opcional e desligado de fábrica. O Drive Assist pode sincronizar suas
viagens, rotas, recargas, diário do carro, custos, estadias do Valet e clipes
recortados do Diário do carro para um servidor
**criado ou hospedado por você** seguindo o padrão aberto
[DriveSync v1](DRIVESYNC-PROTOCOL.md) (em **Config → Integrações → DriveCompanion**).
Não há servidor na nuvem nem servidor embutido neste repositório: nada sai do carro
se você não ativar e informar o seu endereço. O seu servidor também pode mandar
edições de volta: custos, itens do diário, juntar e dividir viagens e os
intervalos de manutenção. A sincronização roda a cada 5 minutos e depois de
viagens e recargas, em qualquer rede. Use um endereço `https://`. Enquanto
ela está ligada, o modo **Automático** do Acesso pelo celular não abre a
página do celular no Wi-Fi de casa. Não testado no carro.

### Música

Ligue **Config → Integrações → Música → Música do celular** e a tela inicial
mostra o que o celular toca pelo carro (Bluetooth, Apple CarPlay ou Android
Auto), de qualquer app, com Anterior, Tocar/Pausar e Avançar. Não é preciso entrar em nenhuma
conta. O Drive Assist lê isso dos próprios apps de música do carro; nenhuma
permissão é pedida, e nada sai do carro. O pequeno equalizador (três controles deslizantes) no canto de cima,
à direita, do cartão abre os ajustes de som do próprio carro, com o equalizador.
**Cartão grande**, na mesma página, mostra a capa do álbum inteira e botões
grandes de Anterior, Tocar/Pausar e Avançar.

Ligue **Busca de letras**, na mesma página, para ver a letra da música. O botão
**Letra** do cartão aumenta o cartão para duas colunas e a altura toda da tela.
No alto ficam a capa, a música, o artista e o álbum. Embaixo vem a letra da música, no tempo dela: a
linha cantada agora em letra grande, a linha anterior e as duas próximas. A
barra embaixo tem Anterior, Tocar/Pausar, Avançar e **✕**, que fecha a letra. O cartão lembra a
sua última escolha, aberta ou fechada, de uma música para a outra e depois que
o carro dorme. O cartão volta ao tamanho normal quando o painel do Home Assistant
aparece, ou quando os outros cartões precisam de mais de uma coluna. Toque em
**Letra** de novo e ele cresce de volta sobre a segunda e a terceira colunas,
por cima dos cartões que estão ali. Feche com **✕** para vê-los de novo. Ele
cede de novo quando chegam mais cartões.

A letra vem do [LRCLIB](https://lrclib.net), um site gratuito de letras. Para
achá-la, o carro envia para lá os nomes da música, do artista e do álbum, uma
vez por música. O carro guarda a letra das últimas 1000 músicas e a capa dos
últimos 200 álbuns, então uma música ouvida de novo não precisa de internet.
Capa errada? Segure o dedo nela. O carro esquece a capa desse álbum e pega a
capa do celular de novo. Algumas músicas só têm letra sem tempo no LRCLIB. O cartão
mostra essa letra também, mas ela não anda sozinha, e um pequeno relógio riscado
aparece no alto: toque na metade de baixo da
letra para descer uma linha, na metade de cima para voltar uma. Para uma música
sem letra nenhuma, o botão Letra fica apagado, e tocar nele diz "Letra não
encontrada para esta música". Letra com tempo um pouco adiantada ou atrasada?
Toque no cadeado no alto. O cartão mostra então todas as linhas. Toque em cada
linha quando ela é cantada: as outras linhas acompanham os seus toques, e o
carro guarda o ajuste dessa música. Um toque move todas as linhas igualmente;
mais toques também corrigem uma letra que vai se atrasando. A seta que volta
desfaz o ajuste, e segurar a capa também. O cadeado fecha sozinho na próxima música. Faça isso parado. Com a chave desligada, o carro não envia nada para
lá.

### Dashcam

A dashcam opcional usa as câmeras 360 do próprio carro e salva legendas de
telemetria (hora, velocidade, marcha, freio, limite de velocidade e tipo de evento) ao lado de cada clipe,
inclusive nos clipes recortados do Diário do carro. Escolha um dos três modos
em **Config → Dashcam** (toque em **(i)** para ver o resumo):

- **Desligada**: câmeras desligadas.
- **Eventos**: mantém os últimos **30 s** na memória RAM sem gravar no
  armazenamento e só salva um clipe quando acontece um evento. O clipe cobre a
  sua **Janela do clipe** (6, 10 ou 30 s) antes e depois do evento
  — impacto forte (com direção: Frente, Traseira, Esquerda, Direita ou
  Embaixo), frenagem de emergência, movimento estacionado ou gravação manual.
  Um impacto conta acima de 10 km/h. A frenagem de emergência precisa de
  15 km/h e frenagem ativa (pedal, regeneração forte ou desaceleração AEB via
  CAN). Frenagens fortes — incluindo toques curtos no freio, frear sobre
  buracos ou em curvas e o rebote da suspensão ao parar — são diferenciadas de
  impactos pela variação de velocidade CAN, largura do pulso e jerk, mantendo
  proteção fixa para impactos de alta força G. O movimento estacionado precisa do
  Monitoramento em P. Com o Monitoramento em P desligado, o modo Eventos
  pausa 30 s depois que você engata o P. Enquanto o **Modo Valet** estiver
  ativo, o modo Eventos grava continuamente sempre que o carro se move (e por
  30 s depois de estacionar) para registrar todas as manobras por completo.
- **Lista de eventos e aprendizado**: eventos de movimento e frenagem ficam
  salvos na lista **Eventos** (acessível pelo **Diário do carro** e por
  **Config → Dashcam**) com classificação tentativa, telemetria e gráfico de
  3 segundos do sensor. Com 1 toque você confirma ou corrige o que aconteceu
  (a partir de 6 classificações, o carro aprende localmente suas ruas e
  frenagens) ou importa o evento para o Diário com um clipe recortado de 5 s.
- **Contínua**: grava clipes de 5 minutos o tempo todo. Um evento só põe uma
  etiqueta nas legendas.

**Gravar** é um botão no painel flutuante, e uma ação que você escolhe em
**Config → Gestos** para um botão do cartão Clima ou um gesto ("Clipe da
dashcam"); o botão do cartão mostra o tempo enquanto grava. Toque em
**Gravar** para iniciar uma **gravação manual longa** a qualquer momento — por
exemplo, logo após uma batida, antes de sair do carro. Ela começa com os 30 s
inteiros da RAM (quando o gravador já estava ligado antes do toque), continua gravando em P (até 30 minutos) e protege todos os segmentos em
**Protegidos**; toque de novo para parar. Ela também para quando o carro
desliga. O botão não aparece no Modo Valet. Um pequeno ícone de câmera na área de
status no topo da barra lateral indica quando a dashcam está armada (pálido) ou gravando
(cor cheia); toque nele para abrir **Config → Dashcam**. O **Monitoramento em P**
grava movimento estacionado **apenas enquanto o carro está acordado** (as
câmeras desligam quando o carro dorme).

Os clipes trazem etiquetas coloridas e filtros (**Todos**, **Eventos**,
**Estacionado**, **Protegidos**), vão para um pen drive ou baixam para o
celular. Leia o [guia da dashcam](DASHCAM.md) antes: as regras de armazenamento
e de gravação variam por região.

A dashcam só funciona em carros com as câmeras 360. O Drive Assist pergunta ao
carro. Se o carro não informar as câmeras, a dashcam fica desligada e a página
Dashcam mostra o que o carro informou. **Configurações → Sistema →
Equipamento do carro** mostra os mesmos valores em qualquer carro.

## Gestos com os dedos

Três, quatro ou cinco dedos na tela fazem coisas sem botão. Um dedo
funciona como sempre. Comece o gesto longe das bordas da tela.

Você escolhe o que cada gesto faz. Deslizar tem dois sentidos: para cima ou
para a direita é mais, para baixo ou para a esquerda é menos. No começo:

| Gesto | O que faz |
|---|---|
| 3 dedos para cima / baixo | Temperatura: a temperatura do carro sobe / desce 1 °C |
| 3 dedos para a direita / esquerda | Ventilador: o ventilador do carro sobe / desce um nível |
| 4 dedos para o lado | Troca o Drive Assist e o CarPlay ou Android Auto |
| Todos os outros gestos | Nada |

Ajuste em **Config → Gestos**:

- **Gestos com vários dedos** liga ou desliga todos. Vêm ligados.
- **Também nas telas de outros apps** faz os gestos funcionarem sobre o mapa,
  a música, o CarPlay e o Android Auto. Esse app também recebe seus dedos: deslizar no mapa
  também move o mapa. Isso precisa de um leitor pequeno que o ModeHelper
  inicia como root (veja [Segurança do ADB e do root](ADB-ROOT-SAFETY.pt-BR.md)).
  Depois de ligar, pode levar um minuto para começar. Vem desligado.
- **3 dedos**, **4 dedos** e **5 dedos** têm três ajustes cada: **Deslizar
  para cima / baixo**, **Deslizar para os lados** e **Toque**. O toque é
  rápido, com todos os dedos juntos, sem mover.
- Um ajuste de deslizar é um destes: **Temperatura** (a temperatura do
  carro, 1 °C por vez), **Régua de conforto** (uma marca mais quente ou mais
  fria), **Ventilador** (um nível por vez), **Volume**, **Brilho da tela** (o ajuste do
  próprio carro, um passo por vez), **Modo mais escuro** (igual nos dois
  sentidos), **Música seguinte /
  anterior** (para a direita ou para cima é a seguinte), trocar com o CarPlay
  ou Android Auto (igual nos dois sentidos), **Home Assistant 1** a **4**, ou
  nada.
- **Modo mais escuro** em um gesto escurece a tela na hora, em qualquer
  tela, a qualquer hora e em qualquer marcha. A chave do Modo mais escuro
  não precisa estar ligada. Um toque ou uma troca de marcha traz a luz de
  volta. Faça o gesto de novo para escurecer de novo. Usa a Escuridão
  definida em **Config → Aparência**.
- **Home Assistant 1** a **4** não fazem nada no carro. O carro avisa o Home
  Assistant, e uma automação lá faz o trabalho (luzes, uma porta). Um toque,
  uma pinça e um botão do cartão Clima também podem usar. Só aparecem com o
  MQTT ligado. Veja o [guia de MQTT](MQTT-GUIDE.md), "Gestures and buttons
  that start an automation".
- **2 dedos** tem um toque, pinçar para dentro (os dedos se aproximam) e
  pinçar para fora. Funcionam só nas telas do Drive Assist, porque outros
  apps usam dois dedos. Enquanto um deles tiver uma ação, um toque com dois
  dedos em uma tela do Drive Assist é um gesto e não chega aos botões
  embaixo dele.
- Um toque ou uma pinça faz uma ação: a recirculação, o desembaçador traseiro, abrir um vão nos
  vidros, desligar o clima, Turbo, Regeneração, silenciar o AVAS, um clipe
  da dashcam, tocar / pausar, Modo mais escuro, trocar com o CarPlay ou Android Auto, abrir o
  CarPlay ou Android Auto, abrir o Drive Assist, Voltar, o portão da garagem,
  Home Assistant 1 a 4, ou nada. Voltar volta uma tela nas telas do Drive
  Assist, e não faz nada na página principal. O portão da garagem só funciona
  enquanto o botão do portão aparece na página principal. O Turbo só aparece com o
  Turbo ligado em Config. O clipe da dashcam só aparece em carro com
  câmeras. Desligar o clima só desliga o clima. A troca abre a tela do
  celular a partir do Drive Assist quando há um celular conectado, e volta
  para o Drive Assist a partir da tela de outro app.
- **Botões do cartão Clima** escolhe os botões abaixo de resfriar e aquecer
  no cartão Clima: **Botão 1** (a recirculação no começo), **Botão 2**
  (abrir um vão nos vidros no começo) e **Botão 3** (nada no começo). Um
  botão pode ser a recirculação, abrir um vão nos vidros, o desembaçador
  traseiro, desligar o clima, Turbo, Regeneração, silenciar o AVAS, um clipe
  da dashcam, abrir o CarPlay ou Android Auto, Home Assistant 1 a 4, ou nada. Um botão em "nada"
  não aparece. No Modo Valet só aparecem os botões do clima.

## Mais coisas que dá para fazer

- **Acesso pelo celular**: leia um QR code na tela do carro para abrir uma página
  no celular com backups, clipes, arquivos de viagem e preços de pedágio e
  estacionamento. Funciona só em P, na rede local.
- **Modo Valet e o PIN**: com o modo Valet ligado, a tela inicial mostra só o
  Clima e o cartão do Valet, o volume da música vai a zero e o Config fica
  fechado (com um PIN definido, o PIN abre). O painel flutuante mostra só o
  clima, e os gestos com os dedos ficam desligados. Em **Config → Segurança** você define um PIN de 4 a 6 dígitos e
  escolhe o que ele protege: encerrar o modo Valet, abrir o Config, ou os dois.
  Sem PIN definido, nada pede PIN. A página do PIN é uma página própria; a
  Config abre depois dela. O PIN não é pedido enquanto o carro vê algo
  seu: o seu iPhone no cabo USB, um Wi-Fi confiável (conectado com a senha,
  ou um dos roteadores conhecidos dele por perto), ou um celular ou
  beacon Bluetooth de confiança perto do carro (o celular não precisa estar
  conectado). **Esqueceu o PIN?** funciona com um aparelho de
  confiança por perto, ou com o carro estacionado no lugar seguro que você
  salvou. O PIN fica só no carro e não entra nos backups.
- **Backup e restauração**: salva seus ajustes, viagens e certificados em um pen
  drive e no carro, com uma senha que você escolhe.
- **Dia e noite** (Config → Aparência), em dois grupos.
  **O carro escurece** vale para todas as telas do carro. **Horário do
  carro**: o carro troca entre o visual claro e o escuro nos seus dois
  horários (06:30 e 18:00 de fábrica). **Sol**: os dois horários seguem o
  nascer e o pôr do sol de onde o carro está. **Sol e câmeras**, só em carro
  com câmeras 360: os horários do sol, e também o visual escuro onde as
  câmeras veem pouca luz por um minuto (uma garagem, um túnel, uma
  tempestade). As câmeras ficam ligadas enquanto o carro está ligado, mesmo
  com a dashcam **Desligada**; nada é gravado por isso. Cada botão mostra os seus dois horários. A escolha do próprio
  carro continua valendo: um carro ajustado para sempre Claro ou sempre
  Escuro fica assim. **O Drive Assist fica** vale só para as telas do Drive
  Assist: **Claro**, **Escuro** ou **Igual ao carro**. Um tema com um visual
  só não mostra este grupo.
- **Modo mais escuro**: à noite, após um minuto dirigindo sem tocar na tela, a
  tela vai para a luz mínima e uma camada escura cobre o Painel. Um toque ou uma
  troca de marcha traz a luz de volta. Funciona só no próprio horário (21:00 às
  06:00 por padrão; arraste as alças na linha de 24 horas). Escuridão deixa
  ainda mais escuro: 0 % é só a luz mínima, 100 % desliga a tela (70 % por
  padrão). Ligue **Em todas as telas** para escurecer todos os apps, não só o
  Painel. O botão Experimentar mostra na hora. Um gesto com os dedos também
  pode ligar na hora: veja os gestos com os dedos.
- **Tradução dos apps do carro** (Config → Integrações): texto melhor nos apps
  Energia, Wi-Fi, Configurações e Permissões do próprio carro. Os arquivos do
  carro não mudam; Remover ou a Limpeza tira. Instalar e Remover esperam o carro em P.
- **Correção noturna do CarPlay** (Config → Integrações): sob um viaduto, num
  túnel ou numa garagem as luzes do carro acendem, e o CarPlay escurece e
  depois clareia. Com isto ligado, o CarPlay segue só o dia/noite da própria
  central. Os arquivos do carro não mudam; Desligar ou a Limpeza tira. Ligar e
  Desligar esperam o carro em P, e uma sessão do telefone aberta nesse momento
  reinicia. Só funciona na versão do serviço para a qual foi feita; em
  qualquer outra, nada muda.
- **Som de travamento**: troca o som que o carro faz ao travar, ou importa o seu.
- **Limpeza**: uma tela que remove o Drive Assist, o auxiliar e o leitor CAN, e
  devolve o som de travamento e os horários de dia/noite do próprio carro —
  útil antes de uma visita à oficina.

## O que o Drive Assist controla

O Drive Assist atua sobretudo em conforto e conveniência: climatização, modo de
condução, regeneração, luz interna, vidros, recarga e o portão opcional do Home
Assistant.

O aplicativo não dirige, freia, acelera, destranca portas nem abre o porta-malas.
Os sinais de portas e carroceria exibidos são apenas de leitura.

Duas chaves afetam sistemas de segurança, e as duas são escolha sua: uma pode
desligar o AEB (frenagem automática de emergência) e outra pode silenciar o AVAS
(o som de aviso para pedestres). O [guia de segurança e privacidade](WELCOME.md)
lista tudo o que o aplicativo pode ler, mudar e enviar.

## Como instalar no carro

O jeito mais fácil para a maioria é o instalador único por USB — veja o
[guia rápido de instalação](QUICK-INSTALL.md). O carro já precisa estar liberado
para instalar aplicativos de terceiros.

Quem já usa ADB tem métodos pelo computador também. Comece pelo guia de escolha em
[Instalação](INSTALL-GUIDE.md).

## Para onde ir agora

- [Instalar o Drive Assist](QUICK-INSTALL.md)
- [Entender o acesso ADB root](ADB-ROOT-SAFETY.md)
- [Conectar o Home Assistant](HOME-ASSISTANT.md)
- [Conectar o ABRP](ABRP.md)
- [Ler a explicação de segurança e privacidade](WELCOME.md)
- [Ver as descobertas técnicas](README.md#technical-library)
