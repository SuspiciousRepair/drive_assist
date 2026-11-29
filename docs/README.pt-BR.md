# Guias do Drive Assist

[English](README.md) · **Português (Brasil)**

O Drive Assist funciona na central do Geely EX2 / Geometry E. Ele lembra
preferências que o sistema original esquece, facilita o uso da climatização,
registra viagens e recargas e pode conectar o carro a serviços controlados por
você.

![Painel do Drive Assist](screenshots/comfort-dashboard-live.png)

## Comece aqui

Para o uso normal, você precisa de poucos guias:

1. **[Veja o que o Drive Assist faz](DRIVER-GUIDE.pt-BR.md)** — painel,
   climatização, estatísticas, recargas, Home Assistant, ABRP e dashcam.
2. **[Instale o aplicativo](QUICK-INSTALL.pt-BR.md)** — use o instalador em um
   único arquivo e um pen drive.
3. **[Entenda a segurança do ADB root](ADB-ROOT-SAFETY.pt-BR.md)** — o poder desse
   acesso e como proteger o carro e a rede de casa.
4. **[Entenda segurança e privacidade](WELCOME.md)** — o que o aplicativo lê,
   controla e não pode fazer.
5. **Conecte outro serviço, se quiser** — Home Assistant e ABRP são opcionais.

## O que você ganha

- Um painel de climatização grande e fácil de consultar.
- Modo de condução e regeneração restaurados automaticamente.
- Histórico diário de distância, energia, eficiência, altitude, viagens,
  estacionamentos e recargas.
- Controle de custos de recarga, inclusive para corrigir sessões anteriores e
  registrar recargas gratuitas.
- Integração opcional com Home Assistant, botão de portão por localização e
  cartões enviados da casa para a tela do carro.
- Dados ao vivo para o A Better Routeplanner e uma dashcam opcional.

O [guia para motoristas](DRIVER-GUIDE.pt-BR.md) apresenta cada recurso com imagens
reais da central do carro.

## Conexões opcionais

- **[Home Assistant](HOME-ASSISTANT.pt-BR.md):** leva bateria, autonomia, posição, recarga e
  outras leituras ao seu próprio servidor.
- **[A Better Routeplanner](ABRP.pt-BR.md):** recebe bateria e localização ao vivo
  para planejar viagens; o uso de OBD2 é opcional.
- **[DriveSync v1 (seu próprio servidor)](DRIVESYNC-PROTOCOL.md):** sincroniza
  opcionalmente viagens, rotas, recargas, diário e clipes com um servidor próprio
  criado ou hospedado por você (desligado de fábrica).
- **[Dashcam](DASHCAM.md):** explica gravação, armazenamento, legendas com dados
  da viagem e cópia para pen drive.

## Ajuda e conteúdo técnico

Os documentos técnicos permanecem detalhados para que as descobertas possam ser
verificadas e reproduzidas:

- [Instalação técnica e solução de problemas](INSTALL-GUIDE.md)
- [Diagnóstico dentro do aplicativo](DIAGNOSTICS.md)
- [Acesso ADB à central](GUIA-ADB-IHU629G.md)
- [Catálogo de dados do veículo](field-catalog.md)
- [Cálculos das estatísticas](TRIP-STATISTICS.md)
- [Arquitetura e segurança, setembro de 2026](archive/ARCHITECTURE-SAFETY-AUDIT.md)
- [Índice completo da documentação](README.md#technical-library)
