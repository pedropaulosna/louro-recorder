<img src="arte/icone.png" width="96" align="right" alt="Logo do Louro Recorder">

# Louro Recorder

Gravador de ligações para Android, **sem root**. Grava as chamadas do WhatsApp e as ligações de operadora, com as duas vozes. Outros apps de chamada pela internet usam o mesmo caminho de áudio, mas ainda não foram testados. Cada gravação recebe um nome que diz de onde veio, quem ligou para quem e a hora. Se quiser, ela também é transcrita automaticamente.

```
2026-12-08 13h46 WhatsApp eu → Maria.wav      (você ligou para a Maria)
2026-12-08 13h46 WhatsApp eu → Maria.txt      (transcrição)
2026-12-08 15h02 Telefone (21) 99999-8888 → eu.wav   (você recebeu)
```

## Antes de usar

- O Louro grava as ligações **do celular em que está instalado**. Instale só no seu próprio celular, ou no de alguém que saiba e concorde. Instalar escondido no celular de outra pessoa é proibido.
- Ele não se esconde: aparece na lista de apps com o ícone do louro e mostra todas as gravações.
- No Brasil, a gravação feita por quem participa da conversa em geral é aceita; divulgar o conteúdo é outra coisa e pode violar a privacidade de quem estava do outro lado. Em outros países a lei pode exigir que todos sejam avisados. Na dúvida, avise. Isto não é orientação jurídica.
- A transcrição é opcional. Quando ligada, o áudio vai para a [OpenRouter](https://openrouter.ai) e para o provedor do modelo escolhido (por padrão, o Gemini, do Google). Sem a chave, nada sai do celular.

## Como funciona

O Android não deixa um app comum gravar ligações. Por isso o Louro tem duas partes:

1. **Gravador** (`src/louro/`): roda no celular com a permissão de *shell* que o ADB dá (`app_process`), sem root.
   - Chamadas pela internet: o áudio da chamada passa por uma *AudioPolicy* com *loopback*. O gravador grava a voz da outra pessoa e devolve o som ao fone na mesma hora. A sua voz vem da captura `VOICE_COMMUNICATION`. O arquivo é um `.wav` de 16 kHz estéreo: canal esquerdo = a outra pessoa, canal direito = você.
   - Ligações de operadora: grava a fonte `VOICE_CALL` (48 kHz, mono).
   - No fim da ligação, dá o nome ao arquivo (`eu → Maria` = você ligou; `Maria → eu` = você recebeu). Nas chamadas pela internet, o sentido vem do `telecom` do Android e o nome vem da notificação da chamada. Nas de operadora, os dois vêm do registro de chamadas.
   - Com a chave da OpenRouter, transcreve em português (modelo padrão `google/gemini-2.5-flash-lite`, custo de frações de centavo de dólar por ligação). Cada canal é transcrito separado, então dá para saber com certeza quem falou cada frase.
2. **App** (`app/`): lista as gravações, toca e mostra a transcrição. Tem um leitor de notificações, que é opcional: serve só para pegar o nome do contato na notificação de chamada do WhatsApp.

Tudo fica em `Armazenamento interno/Louro` (`/sdcard/Louro`).

## O que precisa

- Android 13 ou mais novo. Testado num Samsung Galaxy S20 FE (Android 13, One UI 5.1). Em outros aparelhos pode precisar de ajuste.
- No celular: *Opções do desenvolvedor* com a depuração USB ou a depuração sem fio ligada.
- No computador:
  - o [ADB (Platform Tools)](https://developer.android.com/tools/releases/platform-tools);
  - o [scrcpy](https://github.com/Genymobile/scrcpy), testado com o 5.0.1 (o gravador usa o `scrcpy-server` dele);
  - para compilar: JDK 17 ou mais novo, Python 3 e um terminal bash (no Windows, o Git Bash). Não precisa do Android SDK.

## Compilar

```bash
./build.sh
```

Gera `build/louro.jar` (o gravador) e `build/LouroRecorder.apk` (o app). Na primeira vez, o script:

- baixa o r8 (D8) do repositório Maven do Google e confere o arquivo pelo SHA-1;
- cria uma chave de assinatura em `keys/`. Ela fica só no seu computador (o Git ignora a pasta). Guarde-a, porque o Android só aceita atualizar o app assinado com a mesma chave.

## Instalar

Com o celular ligado no ADB:

```bash
./instalar.sh
```

O script pergunta se o dono do celular sabe e concorda. Depois instala o app, envia o gravador e o liga. Se o gravador já estiver rodando, o script o desliga antes de trocar os arquivos. Se houver uma ligação sendo gravada, ele não interrompe: pede para rodar de novo quando ela acabar.

**Depois de reiniciar o celular, o gravador precisa ser ligado de novo** (ainda não liga sozinho):

```bash
adb shell sh /data/local/tmp/louro.sh          # liga
adb shell sh /data/local/tmp/louro.sh status   # ligado ou desligado, e as últimas linhas do log
adb shell sh /data/local/tmp/louro.sh parar    # desliga
```

> No Git Bash do Windows, ponha `MSYS_NO_PATHCONV=1` antes dos comandos `adb` que têm caminhos do celular (ou use o PowerShell). Sem isso, o Git Bash troca `/data/...` por um caminho do Windows.

## Nome do contato nas chamadas do WhatsApp

O WhatsApp não informa ao Android quem está na chamada. O nome aparece só na notificação da chamada. Para o Louro ler essa notificação, procure **Acesso a notificações** nas Configurações do celular e ligue o *Louro Recorder*. Também dá para ligar pelo ADB:

```bash
adb shell cmd notification allow_listener com.louro.recorder/com.louro.recorder.Ouvinte
```

O app só guarda o nome da chamada em andamento, nada mais. Sem esse acesso, o arquivo sai com `desconhecido` no lugar do nome.

## Transcrição (opcional)

1. Crie uma chave em [openrouter.ai/keys](https://openrouter.ai/keys) e coloque créditos.
2. Salve a chave num arquivo, por exemplo `keys/openrouter.txt` (o Git ignora a pasta), e envie para o celular:
   ```bash
   adb push keys/openrouter.txt /data/local/tmp/louro_openrouter.key
   adb shell chmod 600 /data/local/tmp/louro_openrouter.key
   ```
3. Opcional: o seu nome nas transcrições (sem ele, você aparece como "Eu") e outro modelo da OpenRouter:
   ```bash
   adb shell "echo dono=Seu Nome > /data/local/tmp/louro.conf"
   adb shell "echo modelo=google/gemini-2.5-flash-lite >> /data/local/tmp/louro.conf"
   ```

O gravador transcreve sozinho as gravações novas e também as antigas que ainda não têm `.txt`. A chave nunca aparece no log.

## Estrutura

| Pasta/arquivo | O que é |
|---|---|
| `src/louro/Main.java` | gravador: captura das chamadas pela internet e de operadora |
| `src/louro/Chamadas.java` | descobre origem, sentido e contato e dá o nome ao arquivo |
| `src/louro/Transcricao.java` | transcrição pela OpenRouter |
| `app/src/` | app: lista, player, transcrição e leitor de notificações (`Ouvinte`) |
| `stubs/` | versões mínimas das classes do Android, só para compilar sem o SDK |
| `tools/mkapk.py` | monta o APK (manifesto binário, recursos e ícone adaptativo) sem o `aapt` |
| `tools/ApkSignV2.java` | assina o APK (esquema v2) |
| `louro.sh` | liga e desliga o gravador no celular |
| `arte/` | logo e ícone |

## Limitações conhecidas

- Precisa ser ligado pelo ADB de novo depois de cada reinício do celular.
- Testado só no Galaxy S20 FE com Android 13. Atualizações do Android, do fabricante ou do WhatsApp podem quebrar a captura.
- Ligações de operadora: ainda falta confirmar, aparelho por aparelho, se a fonte `VOICE_CALL` traz as duas vozes.

## Próximos passos

- Aviso fixo na tela enquanto o gravador estiver ligado e tela de consentimento no primeiro uso.
- Buscar o nome na lista de contatos do celular.
- Ligar sozinho depois de reiniciar.

## Créditos

- [scrcpy](https://github.com/Genymobile/scrcpy) (Genymobile, Apache-2.0): o gravador usa as classes `Workarounds` e `FakeContext` do `scrcpy-server`, que o `instalar.sh` copia da sua instalação do scrcpy. Nada do scrcpy é distribuído aqui.
- r8/D8 (Google): converte as classes Java para o formato do Android. O `build.sh` baixa do repositório oficial.

## Licença

Ainda não definida.
