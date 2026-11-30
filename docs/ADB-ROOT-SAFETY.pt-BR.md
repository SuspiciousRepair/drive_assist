# ADB root dá acesso total à central do carro

[English](ADB-ROOT-SAFETY.md) · **Português (Brasil)**

> [!WARNING]
> O ADB root é um terminal de administrador na central do veículo. Quem consegue
> acessá-lo pode executar comandos, instalar ou substituir aplicativos, ler dados,
> usar recursos expostos ao Android e alterar arquivos do sistema sem uma
> confirmação na tela do carro.

Esse acesso é útil para instalar e estudar o Drive Assist, mas não é um recurso
comum de consumidor. Trate a central como um computador desbloqueado que viaja
com você e depois se conecta à rede da sua casa.

## O que um invasor poderia descobrir ou alterar

Dependendo dos aplicativos e permissões da central, o acesso pode expor:

- localização atual e anterior, trajetos frequentes e onde o carro fica parado;
- bateria, recarga, velocidade, portas, climatização e outros dados do veículo;
- nomes de redes Wi-Fi, informações da rede, aparelhos pareados e credenciais;
- imagens das câmeras externas e arquivos guardados por aplicativos;
- instalação de software persistente ou funcionamento contínuo capaz de
  descarregar a bateria de 12 V.

Ter root na central multimídia não significa automaticamente controlar direção
ou freios. Mesmo assim, existe um risco sério para a privacidade, a rede da casa,
a confiabilidade da central e as interfaces do veículo.

## Saiba o que o instalador do Drive Assist adiciona

Uma instalação normal por USB possui quatro partes identificáveis, mais três opcionais que você mesmo adiciona:

| Nome | Pacote Android | Para que serve |
| :--- | :--- | :--- |
| Drive Assist | `com.geely.drivemem` | O painel, as configurações, as estatísticas e as integrações opcionais que você usa. |
| ModeHelper | `com.geely.modehelper` | Um pequeno auxiliar privilegiado para operações compatíveis do sistema e do veículo. Ele possui muito mais acesso que um aplicativo comum. |
| Instalador do Drive Assist | `com.geely.installer` | Instala os dois pacotes acima e depois remove a si mesmo. Ele não deve permanecer instalado. |
| Leitor CAN (`roadcastd`) | Não é um pacote Android | Um programa pequeno que o ModeHelper inicia como root pelo ADB local do carro. Ele lê o barramento CAN do carro e nunca envia nada para ele. Fica sempre ativo enquanto o Drive Assist e o ModeHelper estão instalados: não há chave. **Configurações → Sistema** mostra o estado dele em **Dados do carro (CAN)**. |
| Leitor de gestos (`da_gestures`) | Não é um pacote Android | O ModeHelper só o inicia enquanto **Gestos com vários dedos** e **Também nas telas de outros apps** (**Configurações → Gestos**) estão ligados. O ModeHelper inicia o próprio código do Drive Assist como root pelo ADB local do carro (`app_process`, com o apk instalado do Drive Assist). Ele só lê a tela de toque, para ver gestos com vários dedos nas telas de outros apps, e diz ao Drive Assist qual gesto viu. Não grava arquivo. Ele para sozinho quando o Drive Assist é atualizado, e o ModeHelper o inicia de novo. Quando você desliga uma das duas chaves, o Drive Assist ignora o leitor, e o ModeHelper o para na próxima vez que o ADB estiver aberto. A **Limpeza** ou um reboot também o param. Para conferir: `adb shell pidof da_gestures`. |
| Tradução dos apps do carro | Não é um pacote Android | Só depois que você toca em Instalar em **Configurações → Integrações → Tradução dos apps do carro**. O ModeHelper coloca cópias corrigidas dos apps Energia, Wi-Fi e Configurações do carro em `/data/local/oem-i18n` e as monta sobre os originais como root, pelo ADB local do carro. Só o texto dos apps muda. O `/system` não é alterado. Remover, ou a **Limpeza**, desmonta as cópias e apaga a pasta. Para conferir: `adb shell grep oem-i18n /proc/self/mountinfo`. |
| Correção noturna do CarPlay | Não é um pacote Android | Só depois de você tocar em Ligar em **Config → Integrações → Correção noturna do CarPlay**. O ModeHelper faz uma cópia do serviço de projeção de telefone do carro (`/system/app/ConnAdaptor/ConnAdaptor.apk`) em `/data/local/carplay-fix`, com uma chamada removida, e monta a cópia sobre o original como root, pelo ADB local do carro. Só faz isso quando o arquivo do carro é a versão conhecida, e confere o resultado. O `/system` não muda. Desligar, ou a **Limpeza**, desmonta e apaga a pasta; uma falha do serviço faz o mesmo. Você pode conferir com `adb shell grep carplay-fix /proc/self/mountinfo`. |
| Despertar do sensor de movimento | Não é um pacote Android | Só quando o sensor de movimento da central não envia nada com o carro fora de P (ele pode ficar mudo depois que a central dorme). O ModeHelper escreve um número em `/sys/class/misc/scp/scp_reset` como root, pelo ADB local do carro: o kernel reinicia o chip dos sensores e o sensor volta a funcionar. No máximo uma vez a cada cinco minutos. Nada é gravado, montado ou deixado em execução. O `car-events.log` ganha uma linha a cada vez. |
| Montagem do PIN do Bluetooth | Não é um pacote Android | Só enquanto você pareia um aparelho Bluetooth que pede um PIN diferente de `0000`: `bt-pin-fix/apply-pin-1234.sh`, ou o comando `BT_PAIR` do ModeHelper. Uma cópia de `/system/etc/bluetooth/btDefSetting.json` com o outro PIN, em `/data/local/bt-pin`, é montada sobre o original como root. O `/system` não é alterado. O `BT_PAIR` desmonta depois do pareamento; `bt-pin-fix/revert-pin-0000.sh`, a **Limpeza** ou um reboot também desmontam. Para conferir: `adb shell grep bt-pin /proc/self/mountinfo`. |

A ferramenta opcional de engenharia SysProbe (`com.geely.sysprobe`) não é
necessária para o uso normal e não faz parte da instalação comum. Se você não
instalou deliberadamente uma ferramenta de diagnóstico, ela não deve aparecer.

No Drive Assist, abra **Configurações → Sistema** para consultar a versão instalada
e o SHA-256 do APK em execução. Quem usa ADB também pode listar os pacotes:

```bash
adb shell pm list packages | grep 'com.geely'
```

Leia as notas da versão antes de atualizar. Elas devem informar se a atualização
adiciona outro pacote, pede uma nova permissão, altera um arquivo do sistema ou
cria uma nova conexão de rede. “Instale este APK” não é uma explicação suficiente
do que será colocado no carro.

## Hábitos mais seguros

1. Instale APKs apenas pela versão oficial do projeto ou compile o código-fonte.
   Nome e ícone conhecidos não provam que um arquivo é seguro.
2. Compare o SHA-256 do APK com o valor publicado na versão antes de instalar.
3. Deixe o ADB pela rede desligado quando não estiver usando. O ModeHelper abre
   o ADB por 5 minutos depois que a central liga, mantém aberto enquanto o carro
   está no Wi-Fi que você definiu como de casa e, fora isso, fecha por tempo. O
   Modo mais escuro, o leitor CAN e o leitor de gestos também o abrem por alguns segundos para o
   passo como root, e fecham logo depois. **Manter o ADB sempre ligado** (Configurações → Sistema) remove esse tempo:
   deixe desligado, a não ser que outro aplicativo precise do ADB. Confirme que
   o ADB está desligado quando você espera que esteja.
4. Coloque o carro em uma rede Wi-Fi de convidados ou IoT isolada. Não libere
   acesso direto a computadores, armazenamento ou outros equipamentos sensíveis.
5. Não publique imagens que mostrem tokens, senhas, endereços de servidores,
   nomes de Wi-Fi, chassi ou localização precisa.
6. Não instale APKs modificados recebidos por mensagens, compartilhamentos de
   arquivos ou fóruns.

O [guia completo de segurança do software](SECURITY-SAFETY.md) explica chaves da
plataforma, permissões privilegiadas, adulteração de APKs, hashes, isolamento da
rede e as descobertas específicas da central IHU629G.
