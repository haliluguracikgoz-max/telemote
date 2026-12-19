// Spanish content (translated from en.mjs; the English version prevails for the legal pages).

export default {
  meta: {
    price: '3,99 US$',
    dateLocale: 'es',
  },

  common: {
    skipLink: 'Saltar al contenido principal',
    homeLabel: 'Página de inicio de Telemote',
    nav: {
      label: 'Principal',
      features: 'Funciones',
      how: 'Cómo funciona',
      pricing: 'Precio',
      support: 'Soporte',
      getApp: 'Descargar la app',
      menu: 'Menú',
    },
    language: {
      label: 'Idioma',
      choose: 'Elige un idioma',
    },
    badges: {
      label: 'Descargar Telemote',
      appStore: 'Descárgalo en el App Store',
      googlePlay: 'Disponible en Google Play',
      comingSoon: 'Próximamente',
    },
    stage: {
      label: 'Telemote en un teléfono que controla un televisor por Wi-Fi',
      tvName: 'Sala',
      status: 'Conectado',
      ok: 'OK',
      ch: 'CANAL',
    },
    pageNames: {
      home: 'Inicio',
      support: 'Soporte',
      privacy: 'Política de privacidad',
      terms: 'Términos de uso',
      deleteAccount: 'Eliminar tu cuenta',
    },
    footer: {
      tagline: 'El control remoto universal de TV para iPhone.',
      product: 'Producto',
      help: 'Ayuda',
      legal: 'Información legal',
      languages: 'Idiomas',
      faq: 'Preguntas frecuentes',
      contact: 'Contactar con soporte',
      disclaimer:
        'Telemote no está afiliado a Samsung, LG, Roku, Google, Amazon, Sony, Vizio, Philips, Panasonic ni Hisense, ni cuenta con su respaldo. Todas las marcas comerciales pertenecen a sus respectivos propietarios.',
      apple:
        'Apple y el logotipo de Apple son marcas comerciales de Apple Inc., registradas en EE. UU. y en otros países. App Store es una marca de servicio de Apple Inc.',
      google: 'Google Play y el logotipo de Google Play son marcas comerciales de Google LLC.',
      copyright: '© {year} {publisher}. Todos los derechos reservados.',
    },
    legal: {
      effective: 'Vigente desde el {date}',
      translationNotice:
        'Para tu comodidad, esta página está disponible en varios idiomas. Si una traducción difiere de la versión en inglés, prevalece la versión en inglés.',
      englishVersion: 'Leer la versión en inglés',
      onThisPage: 'En esta página',
      questions: '¿Tienes preguntas? Escríbenos a {email}.',
      backToTop: 'Volver arriba',
    },
  },

  pages: {
    home: {
      title: 'Telemote: control remoto universal de TV para iPhone',
      description:
        'Haz de tu iPhone un control remoto rápido y elegante para Samsung, LG, Roku, Android TV y Google TV, por Wi-Fi. {hours} horas gratis y luego {price} al año.',
      hero: {
        eyebrow: 'Control remoto universal de TV para iPhone',
        title: 'Tu televisor, al alcance de la mano.',
        lead:
          'Telemote convierte tu iPhone en un control remoto rápido y elegante para tu smart TV. Encuentra el televisor en tu red Wi-Fi, se vincula en unos pocos toques y pone bajo tu pulgar todos los botones que necesitas.',
        note: 'Gratis durante {hours} horas después de iniciar sesión; luego, {price} al año.',
        secondary: 'Descubre cómo funciona',
      },
      brands: {
        title: 'Compatible con los televisores que ya tienes',
        list: ['Samsung', 'LG', 'Roku', 'Android TV', 'Google TV'],
        note:
          'Smart TV de Samsung a partir de 2016, televisores LG con webOS, televisores y reproductores de streaming Roku, y televisores y dispositivos de streaming con Android TV o Google TV.',
      },
      how: {
        title: 'Cómo funciona',
        intro:
          'Sin hardware adicional y sin nada que instalar en el televisor. Solo necesitas que tu iPhone y tu televisor estén en la misma red Wi-Fi.',
        steps: [
          {
            title: 'Usa la misma red Wi-Fi',
            body:
              'Conecta tu iPhone a la red que usa tu televisor. Telemote te pide acceso a la red local para poder detectarlo.',
          },
          {
            title: 'Encuentra tu televisor',
            body: 'Los televisores de tu red aparecen solos. También puedes escribir la dirección IP de tu televisor.',
          },
          {
            title: 'Vincúlalo una sola vez',
            body:
              'Permite la conexión en el televisor o escribe el código que aparece en pantalla. Telemote te guía paso a paso según la marca de tu televisor.',
          },
          {
            title: 'Toma el control',
            body:
              'Navega, cambia el volumen y los canales, controla la reproducción y mucho más. Los comandos van directamente a tu televisor.',
          },
        ],
      },
      features: {
        title: 'Todo lo que debe hacer un control remoto',
        intro: 'Diseñado para usarse con una mano y pensado para ser rápido, con los botones que usas cada día.',
        items: [
          {
            title: 'El control remoto completo',
            body:
              'Teclas de dirección y OK, Atrás, Inicio y Menú, volumen y silencio, canales, encendido, controles de reproducción y teclado numérico.',
          },
          {
            title: 'Solo botones que funcionan',
            body: 'Telemote muestra solo los controles que admite tu televisor, así que cada botón que ves sirve para algo.',
          },
          {
            title: 'Encuentra tu televisor',
            body: 'Los televisores de tu red Wi-Fi aparecen solos, listos para conectarse. O escribe una dirección IP.',
          },
          {
            title: 'Vinculación guiada',
            body:
              'Pasos claros para cada marca: permite el teléfono en Samsung, acepta en LG, escribe un código en Android TV y Google TV, y cambia un ajuste en Roku.',
          },
          {
            title: 'Como un control remoto de verdad',
            body:
              'Cada pulsación se acompaña de una respuesta háptica nítida y una señal visual. Si un comando falla, lo sabes al instante.',
          },
          {
            title: 'Pruébalo sin televisor',
            body: 'El televisor de demostración responde a cada botón, para que explores Telemote antes de conectar el tuyo.',
          },
          {
            title: 'Ayuda integrada',
            body:
              'Una guía de solución de problemas revisa las causas habituales según la marca, como la red Wi-Fi, la VPN o los ajustes del televisor.',
          },
          {
            title: 'Todos tus televisores',
            body: 'Guarda los televisores de tu casa y cambia de uno a otro desde el menú de televisores.',
          },
          {
            title: 'Enciende el televisor',
            body: 'Si tu televisor lo permite, sácalo del modo de espera por la red, directamente desde tu iPhone.',
          },
          {
            title: 'Habla tu idioma',
            body: 'Inglés, francés, español, turco y árabe, en modo claro u oscuro.',
          },
        ],
      },
      privacy: {
        title: 'Privacidad desde el diseño',
        intro: 'Telemote es un control remoto, no un negocio de datos.',
        points: [
          {
            title: 'Sin anuncios ni rastreo',
            body: 'Sin publicidad, sin identificadores publicitarios y sin rastreo a través de apps o sitios web.',
          },
          {
            title: 'Tu cuenta es solo un correo electrónico',
            body: 'Inicia sesión con un código de un solo uso que te enviamos por correo electrónico. Sin contraseña ni perfil.',
          },
          {
            title: 'Los comandos no salen de casa',
            body:
              'Tu iPhone se comunica directamente con tu televisor a través de tu red doméstica. Los comandos nunca pasan por nuestros servidores.',
          },
          {
            title: 'Los datos de tus televisores se quedan en tu iPhone',
            body: 'Los nombres, las direcciones y las claves de vinculación de tus televisores se guardan solo en tu dispositivo; las claves, en el llavero de iOS.',
          },
          {
            title: 'Elimina tu cuenta cuando quieras',
            body: 'Hazlo desde la app y sus datos se borran de nuestros servidores al instante, y de nuestras copias de seguridad en un plazo de tres meses.',
          },
        ],
        link: 'Lee la política de privacidad',
      },
      pricing: {
        title: 'Un precio único y sencillo',
        intro: 'Todas las funciones incluidas. Sin anuncios, sin planes por niveles y sin sorpresas.',
        plan: 'Suscripción anual de Telemote',
        free: '{hours} horas gratis',
        freeDetail: 'Tu tiempo gratis empieza la primera vez que inicias sesión.',
        price: '{price}',
        per: 'al año',
        priceNote: 'Los precios varían según el país, y la app te muestra el tuyo antes de comprar.',
        points: [
          'Todas las funciones y actualizaciones incluidas',
          'Se renueva cada año hasta que la canceles',
          'Cancélala cuando quieras en los ajustes de suscripciones del App Store',
          'No se cobra nada cuando terminan las horas gratis: solo te suscribes si tú quieres',
        ],
      },
      faq: {
        title: 'Preguntas y respuestas',
        items: [
          {
            q: '¿Con qué televisores funciona Telemote?',
            a:
              'Con smart TV de Samsung a partir de 2016 (Tizen), smart TV de LG con webOS, televisores Roku y reproductores de streaming Roku, y televisores y dispositivos de streaming con Android TV o Google TV. Tu iPhone y tu televisor deben estar en la misma red Wi-Fi.',
          },
          {
            q: '¿Necesito una cuenta?',
            a:
              'Sí. Inicias sesión con tu dirección de correo electrónico y un código de 6 dígitos que te enviamos a ese correo, sin contraseña. Tu cuenta guarda tus horas gratis y tu suscripción, y puedes eliminarla desde la app en cualquier momento.',
          },
          {
            q: '¿Cómo funcionan las horas gratis?',
            a:
              'Las primeras {hours} horas después de tu primer inicio de sesión son gratis y con todas las funciones. Después, Telemote requiere la suscripción anual. No se cobra nada automáticamente cuando terminan las horas gratis.',
          },
          {
            q: '¿Cuánto cuesta Telemote?',
            a:
              '{price} al año en Estados Unidos. En otros países, el precio lo fija el App Store y la app te lo muestra antes de que compres. La suscripción se renueva cada año hasta que la canceles.',
          },
          {
            q: '¿Cómo cancelo la suscripción?',
            a:
              'En tu iPhone, abre Ajustes, toca tu nombre y luego Suscripciones, elige Telemote y cancela la suscripción. Hazlo al menos 24 horas antes de la fecha de renovación para evitar el siguiente cobro. Conservas el acceso hasta el final del año que pagaste.',
          },
          {
            q: '¿Telemote necesita conexión a internet?',
            a:
              'Para iniciar sesión necesitas conexión a internet. Para controlar tu televisor solo necesitas el Wi-Fi de tu casa: los comandos van directamente de tu iPhone al televisor.',
          },
          {
            q: '¿Qué modelos de iPhone son compatibles?',
            a: 'Telemote funciona en iPhone con iOS {minimumOS} o posterior.',
          },
          {
            q: '¿Qué datos recopila Telemote?',
            a:
              'Muy pocos: tu dirección de correo electrónico para tu cuenta, el estado de tu suscripción y, si la medición de Apple Ads está activada, si instalaste la app desde un anuncio de Apple Ads. Si aceptas, la app también nos envía datos de uso y diagnóstico que no están vinculados a tu cuenta. No hay anuncios ni rastreo, y los datos de tus televisores se quedan en tu iPhone. Encontrarás todos los detalles en la [política de privacidad](page:privacy).',
          },
          {
            q: '¿Telemote es de alguna marca de televisores?',
            a:
              'No. Telemote es una app independiente: no está afiliada a Samsung, LG, Roku, Google ni a ningún otro fabricante de televisores, ni cuenta con su respaldo.',
          },
        ],
        more: 'Encontrarás más respuestas en [Soporte](page:support).',
      },
      download: {
        title: 'Descarga Telemote',
        body: 'El control remoto universal de TV para iPhone. Gratis durante {hours} horas después de iniciar sesión.',
      },
    },

    support: {
      title: 'Ayuda y soporte · Telemote',
      description:
        'Ayuda con Telemote: acceso a la red local, vinculación de televisores Samsung, LG, Roku y Android TV, encendido del televisor, tu suscripción y tu cuenta.',
      h1: '¿Cómo podemos ayudarte?',
      intro: 'Respuestas a las preguntas más frecuentes sobre Telemote. ¿Aún necesitas ayuda? Escríbenos.',
      contact: {
        title: 'Contactar con soporte',
        body: 'Escríbenos a {email} y te responderemos.',
        tips:
          'Indícanos el modelo de tu teléfono, la marca y el modelo de tu televisor, y lo que ves en la pantalla. Así podremos encontrar la solución más rápido.',
      },
      sectionsLabel: 'Temas',
      sections: [
        {
          id: 'getting-started',
          title: 'Primeros pasos',
          items: [
            {
              q: '¿Por qué Telemote pide acceso a la red local?',
              a:
                'Para encontrar tu televisor y enviarle comandos, Telemote se comunica con los dispositivos de tu red Wi-Fi. En el iPhone y en Android 17 o versiones posteriores, el teléfono te pide que lo permitas la primera vez. Este acceso solo se usa para los televisores de tu casa, y los datos de tu red nunca salen de tu teléfono.',
            },
            {
              q: 'No permití el acceso a la red local. ¿Cómo lo activo?',
              a: [
                'Los pasos dependen de tu teléfono:',
                {
                  list: [
                    '**iPhone:** abre la app Ajustes, ve a Privacidad y seguridad > Red local y activa Telemote. Si Red local ya está activada, desactívala y vuelve a activarla. Si el problema persiste, reinicia este dispositivo.',
                    '**Android 17 o versiones posteriores:** abre la configuración del teléfono, ve a Aplicaciones > Telemote > Permisos > Dispositivos cercanos y elige Permitir.',
                    '**Android 16 o versiones anteriores:** Telemote no necesita ningún permiso para acceder a tu red local, así que no hay nada que activar.',
                  ],
                },
                'En Telemote, la pantalla de solución de problemas también tiene un botón que abre la página de Telemote en la configuración del teléfono.',
              ],
            },
            {
              q: 'Mi televisor no aparece en la lista.',
              a: [
                'Revisa lo siguiente y vuelve a buscar:',
                {
                  list: [
                    'El televisor está encendido o configurado para seguir conectado en modo de espera.',
                    'Tu teléfono y el televisor están en la misma red. Las redes de invitados y las redes separadas de 2,4 GHz y 5 GHz pueden aislarlos.',
                    'En el iPhone y el iPad, Red local está activada para Telemote. Si está desactivada o no parece funcionar, sigue los pasos para iPhone que aparecen más arriba, en «No permití el acceso a la red local».',
                    'No hay ninguna VPN activa o, si la hay, permite el acceso a la red local.',
                    'Tu router no aísla los dispositivos entre sí (aislamiento de AP o de clientes), algo habitual en las redes de invitados.',
                  ],
                },
                'Un televisor encendido puede dejar de responder a los demás dispositivos de la red. Reiniciarlo suele solucionar el problema: en un televisor **Samsung** encendido, mantén pulsado el botón de encendido de su propio control remoto hasta que la pantalla se apague y vuelva a encenderse; en los de **otras marcas**, apaga el televisor, desenchúfalo durante un minuto, vuelve a enchufarlo y enciéndelo. Después de reiniciarlo, espera hasta dos minutos y vuelve a buscar.',
                'Si el televisor está encendido pero sigue sin aparecer en la lista, toca Escribir dirección IP en Telemote y escribe la dirección IP del televisor. La encontrarás en sus ajustes de red.',
              ],
            },
            {
              q: '¿Dónde encuentro la dirección IP de mi televisor?',
              a: [
                'En los ajustes de red del televisor:',
                {
                  list: [
                    '**Samsung:** Configuración > General > Red > Estado de red > Configuración de IP. En modelos de 2022 o posteriores: Configuración > Todos los ajustes > Conexión > Red > Estado de red > Configuración de IP.',
                    '**LG:** Todos los ajustes > General > Red y, después, Conexión Wi-Fi o Conexión por cable. En modelos anteriores, Red está directamente en Todos los ajustes.',
                    '**Roku:** Configuración > Red > Acerca de.',
                    '**Android TV y Google TV:** Configuración > Red e Internet y, después, tu red. En algunos modelos: Configuración > Preferencias del dispositivo > Información > Estado.',
                  ],
                },
              ],
            },
          ],
        },
        {
          id: 'pairing',
          title: 'Vincular tu televisor',
          items: [
            {
              q: 'Samsung',
              a: [
                'La primera vez que te conectas, tu televisor pregunta si quieres permitir este teléfono. Selecciona **Permitir** con el control remoto del televisor.',
                'Si se denegó el teléfono, abre en el televisor Configuración > General > Administrador de dispositivos externos > Administrador de conexión de dispositivos > Lista de dispositivos, permite o elimina el teléfono y vuelve a intentarlo. En los modelos más recientes, el Administrador de dispositivos externos está en Configuración > Todos los ajustes > Conexión.',
              ],
            },
            {
              q: 'LG',
              a: [
                'En el televisor aparece una solicitud de tu teléfono. Selecciona **Aceptar** con el control remoto del televisor.',
                'En modelos anteriores, activa primero LG Connect Apps en Configuración > Red. Si rechazaste la solicitud, vuelve a intentarlo y elige Aceptar.',
              ],
            },
            {
              q: 'Roku',
              a: [
                'Los televisores y reproductores Roku deben permitir el control desde apps móviles:',
                {
                  steps: [
                    'Pulsa Inicio en el control remoto de Roku.',
                    'Ve a Configuración > Sistema > Configuración avanzada del sistema > Control mediante apps móviles.',
                    'Elige Habilitado. En algunos modelos, abre primero Acceso a la red.',
                  ],
                },
                'Si no ves la opción Control mediante apps móviles, ve a Configuración > Sistema > Configuración avanzada del sistema > Control externo > Acceso a la red y elige Predeterminado. Elige Permisivo solo si Predeterminado no funciona: también permite que dispositivos fuera de tu red doméstica controlen el televisor.',
              ],
            },
            {
              q: 'Android TV y Google TV',
              a: [
                'Tu televisor muestra un código. Escríbelo en Telemote para vincularlo.',
                'Si la vinculación falla, comprueba que Android TV Remote Service esté activado y actualizado: Configuración > Apps > Ver todas las apps > Mostrar apps del sistema. Si el televisor pide vincularse una y otra vez, abre ahí Android TV Remote Service, elige Borrar almacenamiento y vuelve a vincularlo.',
              ],
            },
            {
              q: 'Mi televisor se restableció o se actualizó y dejó de responder.',
              a:
                'Vuelve a vincularlo desde el menú de televisores de Telemote. Tendrás que aceptar en el televisor o escribir un código nuevo.',
            },
          ],
        },
        {
          id: 'power',
          title: 'Encender el televisor',
          items: [
            {
              q: '¿Telemote puede encender mi televisor?',
              a: [
                'Sí, si el televisor lo permite. La mayoría de los televisores necesitan un ajuste para seguir accesibles en modo de espera:',
                {
                  list: [
                    '**Samsung:** activa Encender con dispositivo móvil en Configuración > General > Red > Configuración experta (modelos de 2022 o posteriores: Configuración > Todos los ajustes > Conexión > Red > Configuración experta).',
                    '**LG:** activa Encender mediante Wi-Fi en Todos los ajustes > General > Dispositivos > Dispositivos externos > Encender TV con el móvil (modelos anteriores: Configuración > General > Mobile TV On).',
                    '**Roku TV:** Inicio rápido de TV, en Configuración > Sistema > Energía, puede mantener el televisor accesible. Los reproductores de streaming permanecen encendidos.',
                    '**Android TV y Google TV:** activa Inicio remoto en Configuración > Red e Internet. Algunos fabricantes lo llaman Espera de red.',
                  ],
                },
              ],
            },
          ],
        },
        {
          id: 'subscription',
          title: 'Suscripción y facturación',
          items: [
            {
              q: '¿Qué pasa cuando terminan mis horas gratis?',
              a:
                'Tu tiempo gratis dura {hours} horas desde tu primer inicio de sesión y se concede una sola vez por dirección de correo electrónico. Cuando termina, Telemote te pide que te suscribas para seguir usando el control remoto, y no se cobra nada automáticamente. Aun así, puedes cerrar sesión, eliminar tu cuenta y leer las páginas legales.',
            },
            {
              q: '¿Cómo me suscribo?',
              a:
                'En Telemote, abre Ajustes y toca Suscribirse, o suscríbete en la pantalla que aparece cuando terminan tus horas gratis. Apple (en el iPhone) o Google Play (en Android) se encarga del pago.',
            },
            {
              q: '¿Cómo restauro mi suscripción en un teléfono nuevo?',
              a:
                'Inicia sesión con el mismo correo electrónico y toca Restaurar compras en la pantalla de suscripción o en Ajustes. Usa la cuenta de Apple (en el iPhone) o la cuenta de Google (en Android) con la que te suscribiste.',
            },
            {
              q: '¿Cómo cancelo o gestiono mi suscripción?',
              a: [
                'En Telemote, abre Ajustes y toca Gestionar suscripción. También puedes cancelarla en la tienda donde te suscribiste:',
                {
                  list: [
                    '**iPhone:** abre Ajustes, toca tu nombre y luego Suscripciones, y elige Telemote. Cancela al menos 24 horas antes de la fecha de renovación para evitar el siguiente cobro.',
                    '**Android:** abre la app Play Store, toca el icono de tu perfil y luego Pagos y suscripciones > Suscripciones, y elige Telemote, o ve a [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions). Cancela antes de la fecha de renovación para evitar el siguiente cobro.',
                  ],
                },
                'Conservas el acceso hasta el final del año que pagaste.',
              ],
            },
            {
              q: '¿Cómo solicito un reembolso?',
              a:
                'En el iPhone, Apple gestiona todos los pagos, así que los reembolsos se solicitan a Apple en [reportaproblem.apple.com](https://reportaproblem.apple.com); nosotros no podemos emitir reembolsos del App Store. En Android, los reembolsos se rigen por las [políticas de reembolso de Google Play](https://support.google.com/googleplay/answer/2479637), que explican cómo solicitarlos.',
            },
            {
              q: '¿Eliminar mi cuenta cancela mi suscripción?',
              a:
                'No. Apple o Google Play factura la suscripción, así que cancélala en los ajustes de suscripciones de tu cuenta de Apple o de tu cuenta de Google Play, como se explica más arriba.',
            },
          ],
        },
        {
          id: 'account',
          title: 'Tu cuenta',
          items: [
            {
              q: 'No recibí el código de inicio de sesión.',
              a:
                'Los códigos se envían desde login@telemote.help y son válidos durante 10 minutos. Revisa la carpeta de spam o correo no deseado y comprueba que escribiste bien tu dirección. Puedes pedir un código nuevo pasados 60 segundos.',
            },
            {
              q: '¿Cómo cierro sesión?',
              a: 'En Telemote, abre Ajustes y toca Cerrar sesión. Para volver a iniciar sesión, necesitarás un código nuevo que te enviaremos por correo.',
            },
            {
              q: '¿Cómo elimino mi cuenta?',
              a:
                'En Telemote, abre Ajustes y toca Eliminar cuenta. ¿Ya no tienes la app? Elimina tu cuenta en la página [Eliminación de la cuenta](page:deleteAccount) con un código que te enviamos por correo electrónico.',
            },
          ],
        },
      ],
    },

    privacy: {
      title: 'Política de privacidad · Telemote',
      description:
        'Cómo trata Telemote tus datos: una cuenta con solo tu correo, sin anuncios ni rastreo, los datos del televisor en tu dispositivo y tus derechos según el RGPD.',
      h1: 'Política de privacidad',
      intro:
        'Telemote es un control remoto de TV para iPhone y Android. Recopilamos el mínimo de datos posible: una dirección de correo electrónico para que puedas iniciar sesión y el estado de tu suscripción. Esta política explica qué datos tratamos, con qué fin y qué opciones tienes.',
      sections: [
        {
          id: 'who-we-are',
          title: 'Quiénes somos',
          blocks: [
            'Telemote es una app publicada por {publisher}, un desarrollador particular establecido en Irlanda (en adelante, «nosotros»). Somos el responsable del tratamiento de los datos personales que se describen en esta política.',
            'Contacto: {email}.',
          ],
        },
        {
          id: 'summary',
          title: 'En resumen',
          blocks: [
            {
              list: [
                'Tu cuenta es solo tu dirección de correo electrónico. La usamos para que inicies sesión con códigos de un solo uso.',
                'Sin anuncios, sin rastreo, sin identificadores publicitarios y sin venta de datos.',
                'Los nombres, las direcciones y las claves de vinculación de tus televisores se quedan en tu dispositivo.',
                'Los comandos van directamente de tu teléfono a tu televisor por tu red doméstica y nunca pasan por nuestros servidores.',
                'Puedes eliminar tu cuenta en cualquier momento, desde la app o en nuestro sitio web.',
              ],
            },
          ],
        },
        {
          id: 'data-we-process',
          title: 'Qué datos tratamos y por qué',
          blocks: [
            { h3: 'Tu cuenta' },
            'Cuando inicias sesión, nos facilitas tu dirección de correo electrónico y te enviamos por correo un código de 6 dígitos. Almacenamos tu dirección de correo electrónico, cuándo se creó tu cuenta, cuándo iniciaste sesión por primera y por última vez, cuándo terminan tus horas gratis y el idioma de tus correos de inicio de sesión.',
            '**Finalidad:** crear tu cuenta, permitirte iniciar sesión, mantenerla segura y concederte tus horas gratis. **Base jurídica:** la ejecución del contrato que tenemos contigo (artículo 6, apartado 1, letra b), del RGPD).',
            { h3: 'Después de eliminar tu cuenta' },
            'Cuando eliminas tu cuenta, conservamos un único registro durante 12 meses: un hash con clave e irreversible de tu dirección de correo electrónico y la fecha de fin de tus horas gratis. Este registro no contiene ninguna dirección de correo electrónico, identificador de cuenta, dirección IP ni datos sobre tus dispositivos o televisores; no permite recuperar tu dirección de correo electrónico y no está vinculado a ningún otro dato. Si vuelves a registrarte con la misma dirección, tus horas gratis no empiezan de nuevo: la nueva cuenta conserva la fecha de fin anterior.',
            '**Finalidad:** evitar que eliminar la cuenta y volver a registrarse con la misma dirección de correo electrónico dé derecho a nuevas horas gratis. **Base jurídica:** nuestro interés legítimo en prevenir el uso abusivo de las horas gratis (artículo 6, apartado 1, letra f), del RGPD). **Plazo de conservación:** 12 meses desde la eliminación; después, el registro se elimina automáticamente. ¿Tienes alguna pregunta al respecto? Escribe a {email}.',
            { h3: 'Códigos de inicio de sesión y sesiones' },
            'Los códigos de inicio de sesión nunca se almacenan de forma legible, sino únicamente como un hash con clave. Cada código es válido durante 10 minutos, y los registros de códigos se eliminan pasadas 24 horas. Estos registros también contienen hashes con clave de tu dirección de correo electrónico y de la dirección IP desde la que se solicitó el código, que utilizamos para limitar los abusos. Los códigos que confirman la eliminación de una cuenta en nuestro sitio web se tratan de la misma manera.',
            'Mientras tienes la sesión iniciada, la app guarda un token de sesión en tu dispositivo: en el iPhone, en el llavero de iOS; en Android, cifrado con una clave guardada en el sistema Android Keystore. Nuestro servidor almacena un hash de ese token, la plataforma, la versión y la compilación de la app con la que se inició la sesión, y cuándo comenzó la sesión y cuándo se usó por última vez.',
            '**Finalidad:** mantener tu sesión iniciada de forma segura y evitar usos indebidos. **Base jurídica:** el contrato que tenemos contigo y nuestro interés legítimo en proteger el servicio (artículo 6, apartado 1, letra f), del RGPD).',
            { h3: 'Tu suscripción' },
            'En el iPhone, compras la suscripción a Apple a través del App Store; en Android, a Google, a través del sistema de facturación de Google Play. Apple o Google procesa el pago; nosotros nunca vemos tus datos de pago. RevenueCat, nuestro proveedor de servicios de suscripción, recibe de Apple o de Google tus registros de compra y de suscripción, junto con información técnica básica sobre la app y tu dispositivo, y los asocia a un identificador de cuenta aleatorio, no a tu dirección de correo electrónico. Nuestro servidor conserva una copia del estado de tu suscripción (si está activa o no, hasta cuándo y si se renueva) y un registro de los eventos de suscripción que ha procesado.',
            '**Finalidad:** darte acceso mientras tu suscripción esté activa. **Base jurídica:** el contrato que tenemos contigo.',
            { h3: 'Datos de conexión' },
            'Cuando la app se comunica con nuestro servidor, se tratan tu dirección IP y los detalles de la solicitud para enviar la respuesta y proteger el servicio, por ejemplo, limitando el número de solicitudes. Nuestros propios registros nunca contienen tu dirección de correo electrónico, tus códigos, tus tokens ni tu dirección IP. Nuestro proveedor de alojamiento conserva durante un tiempo limitado registros estándar de las solicitudes, que incluyen direcciones IP.',
            '**Base jurídica:** nuestro interés legítimo en prestar y proteger el servicio.',
            { h3: 'Correos enviados a soporte' },
            'Si escribes a {emailAddress}, usamos tu dirección de correo electrónico y tu mensaje para responderte, y solo los conservamos durante el tiempo necesario para ayudarte y dejar constancia de tu solicitud.',
            '**Base jurídica:** nuestro interés legítimo en responderte o, si tu mensaje se refiere a tu cuenta o a tu suscripción, el contrato que tenemos contigo.',
            { h3: 'Medición de instalaciones de Apple Ads' },
            'Esto solo se aplica a la app para iPhone. Cuando la medición de Apple Ads está activada, la app obtiene un token del framework AdServices de Apple, y RevenueCat lo envía a Apple. Apple responde si instalaste Telemote desde un anuncio de Apple Ads y, en ese caso, aporta datos de ese anuncio, como los identificadores de su campaña, su grupo de anuncios y su palabra clave. RevenueCat conserva esa respuesta junto con tus registros de compra, asociada a tu identificador de cuenta aleatorio. La app para Android no realiza ninguna medición publicitaria. Telemote no usa el identificador de publicidad de tu dispositivo (el IDFA en el iPhone, el ID de publicidad en Android), no te rastrea en otras apps ni sitios web y no muestra anuncios.',
            '**Finalidad:** saber si nuestros anuncios en el App Store funcionan. **Base jurídica:** en el Espacio Económico Europeo, el Reino Unido y Suiza, tu consentimiento (artículo 6, apartado 1, letra a), del RGPD); en los demás países, nuestro interés legítimo en medir nuestro propio marketing (artículo 6, apartado 1, letra f), del RGPD).',
            '**Tu elección:** si el país de tu cuenta del App Store está en el Espacio Económico Europeo, el Reino Unido o Suiza, o si la app no puede determinarlo, la app te pide tu consentimiento una sola vez y no mide nada sin él. En los demás países, la medición está activada salvo que la desactives. Para cambiar tu elección en cualquier momento, abre Ajustes en Telemote y activa o desactiva **Medición de Apple Ads** en la sección Privacidad. Si la desactivas, se detiene a partir de ese momento; un token que ya se haya enviado no se puede recuperar.',
            { h3: 'Datos de uso y diagnóstico' },
            'La app te pregunta una sola vez, mientras la configuras, si quieres compartir con nosotros datos de uso y diagnóstico. Lo pregunta en todos los países, y la opción está desactivada hasta que aceptes: antes de que respondas, y si no aceptas, la app no registra ni envía ningún dato de uso ni de diagnóstico. Si aceptas, envía a nuestro servidor lo siguiente:',
            {
              list: [
                '**Eventos de uso:** registros breves de lo que ocurre en la app, como el éxito o el fallo de una vinculación con un televisor (con la marca del televisor y cuánto tardó o el tipo de error), el fallo de un comando, la aparición de la pantalla de suscripción o la finalización de una compra. También incluyen datos técnicos como la versión de la app, la versión de iOS o de Android y el idioma de la app.',
                '**Informes de diagnóstico:** informes sobre los fallos, los bloqueos y el rendimiento de la app (en el iPhone, iOS los prepara para la app mediante MetricKit). Incluyen datos técnicos como la versión de la app, la versión de iOS o de Android, el modelo del dispositivo y el punto del código de la app en el que se produjo un problema. Antes de enviar un informe, la app elimina de él el texto de los mensajes de error.',
              ],
            },
            'Estos datos nunca incluyen tu dirección de correo electrónico, direcciones IP o MAC, nombres de redes Wi-Fi o de dispositivos, ni los nombres, modelos o identificadores de tus televisores. Nuestro servidor los guarda sin tu identificador de cuenta, sin tu dirección IP y sin ningún identificador de dispositivo, así que no están vinculados a ti.',
            '**Finalidad:** detectar y corregir fallos, y hacer que la vinculación y las conexiones sean más fiables. **Base jurídica:** tu consentimiento (artículo 6, apartado 1, letra a), del RGPD). **Plazo de conservación:** los eventos de uso se eliminan automáticamente 12 meses después de llegar a nuestro servidor, y los informes de diagnóstico, pasados 90 días.',
            '**Tu elección:** para cambiar tu respuesta en cualquier momento, abre Ajustes en Telemote y activa o desactiva la opción **Compartir datos de uso y diagnóstico** en la sección Privacidad. Si la desactivas, se deja de compartir a partir de ese momento y se eliminan los eventos de uso que aún estén pendientes de envío en tu dispositivo. Los datos que ya nos han llegado no están vinculados a ti, así que no podemos localizar los tuyos para darte una copia o eliminarlos; se eliminan según los plazos indicados arriba. Esta elección es independiente de la medición de Apple Ads.',
            'Aparte de la medición de instalaciones de Apple Ads descrita más arriba, Telemote no contiene software publicitario ni de analítica de terceros: los eventos de uso y los informes de diagnóstico solo se envían a nuestro propio servidor. Por otra parte, si activas en los ajustes de tu iPhone la opción de compartir datos con los desarrolladores de apps, Apple puede compartir con nosotros informes de fallos y estadísticas de uso conforme a su propia política de privacidad. Del mismo modo, si permites que tu dispositivo Android comparta datos de uso y diagnóstico con Google, Google puede compartir con nosotros, a través de Google Play, informes de fallos y estadísticas de rendimiento de la app conforme a su propia política de privacidad.',
          ],
        },
        {
          id: 'on-your-device',
          title: 'Lo que se queda en tu dispositivo',
          blocks: [
            'Los televisores que guardas, con sus nombres, direcciones de red y direcciones de hardware, así como las claves, los tokens y los certificados que se usan para vincularlos, se almacenan únicamente en tu dispositivo y nunca se nos envían. En el iPhone, los secretos de vinculación se guardan en el llavero de iOS. En Android, se cifran con una clave guardada en el sistema Android Keystore, y la app desactiva las copias de seguridad de sus datos, así que nada de ello acaba en las copias de seguridad de Google.',
            'En el iPhone, Telemote usa el permiso de red local únicamente para encontrar y controlar los televisores de tu casa. En Android, usa el acceso a internet y a la red, con multidifusión Wi-Fi para descubrir televisores; en Android 17 o versiones posteriores, también pide permiso para acceder a tu red local (Dispositivos cercanos, en la configuración de Android), que usa únicamente para encontrar y controlar tus televisores y nunca para determinar tu ubicación. Los comandos van directamente de tu teléfono a tu televisor; el nombre de tu red Wi-Fi y otros datos de tu red nunca se nos envían. Tu televisor y los servicios de su fabricante tratan los datos conforme a la política de privacidad del propio fabricante.',
          ],
        },
        {
          id: 'what-we-dont-do',
          title: 'Lo que no hacemos',
          blocks: [
            {
              list: [
                'No mostramos anuncios ni usamos identificadores publicitarios, por lo que la app nunca te pide permiso para rastrearte.',
                'No vendemos ni alquilamos tus datos, ni los compartimos con fines publicitarios.',
                'No elaboramos perfiles sobre ti ni tomamos decisiones automatizadas que produzcan efectos jurídicos en ti o te afecten significativamente de modo similar.',
              ],
            },
          ],
        },
        {
          id: 'providers',
          title: 'Proveedores de servicios',
          blocks: [
            'Estos proveedores tratan datos personales por cuenta nuestra, como encargados del tratamiento, en virtud de sus condiciones de tratamiento de datos y únicamente para prestar su servicio:',
            {
              table: {
                head: ['Proveedor', 'Función', 'Datos', 'Ubicación'],
                rows: [
                  ['Railway', 'Aloja nuestro servidor, nuestra base de datos y este sitio web', 'Datos de cuenta, de sesión y de suscripción; eventos de uso e informes de diagnóstico; registros de solicitudes', 'Estados Unidos (región US West)'],
                  ['Resend', 'Envía los correos con tus códigos de inicio de sesión y de eliminación, y recibe los correos enviados a soporte', 'Dirección de correo electrónico, correos con tus códigos, correos enviados a soporte y registros de entrega', 'Unión Europea (Irlanda)'],
                  ['RevenueCat', 'Gestiona el estado de las suscripciones y, en el iPhone, mide las instalaciones de Apple Ads', 'Identificador de cuenta aleatorio, registros de compra, información básica de la app y del dispositivo y, en el iPhone, token e información de instalación de Apple Ads', 'Estados Unidos'],
                ],
              },
            },
            'Apple vende la suscripción en el App Store, procesa tu pago y gestiona Apple Ads; Google vende la suscripción en Google Play y procesa tu pago. Cada una actúa como responsable del tratamiento independiente, conforme a su propia política de privacidad.',
          ],
        },
        {
          id: 'transfers',
          title: 'Transferencias internacionales',
          blocks: [
            'Nuestro servidor y nuestra base de datos se encuentran en Estados Unidos, y algunos de nuestros proveedores tienen su sede allí. Cuando los datos personales salen del Espacio Económico Europeo, nos basamos en las garantías que establece el RGPD, como las cláusulas contractuales tipo de la Comisión Europea incluidas en las condiciones de tratamiento de datos de nuestros proveedores o, cuando sea aplicable, una decisión de adecuación. Puedes solicitarnos más información.',
          ],
        },
        {
          id: 'retention',
          title: 'Cuánto tiempo conservamos los datos',
          blocks: [
            {
              list: [
                '**Datos de la cuenta:** hasta que elimines tu cuenta.',
                '**Registro conservado tras eliminar una cuenta:** 12 meses desde la eliminación; después se elimina automáticamente.',
                '**Códigos de inicio de sesión y de eliminación:** válidos durante 10 minutos; los registros se eliminan pasadas 24 horas.',
                '**Sesiones:** una sesión caduca tras 90 días sin uso; los tokens caducados se eliminan, y los registros de las sesiones finalizadas, pasados 30 días.',
                '**Estado de la suscripción:** hasta que elimines tu cuenta. Los registros de los eventos de suscripción procesados se conservan durante 180 días y dejan de estar vinculados a ti cuando eliminas tu cuenta.',
                '**Eventos de uso e informes de diagnóstico:** los eventos de uso se eliminan automáticamente 12 meses después de llegar a nuestro servidor, y los informes de diagnóstico, pasados 90 días.',
                '**Copias de seguridad:** realizamos copias de seguridad automáticas de nuestra base de datos. Los datos eliminados pueden permanecer en ellas hasta que caduquen, como máximo tres meses después.',
              ],
            },
            'RevenueCat conserva los registros de compra y la información de instalación de Apple Ads asociados a tu identificador de cuenta aleatorio. Cuando eliminas tu cuenta, hacemos que RevenueCat también los elimine.',
          ],
        },
        {
          id: 'your-rights',
          title: 'Tus derechos',
          blocks: [
            'De acuerdo con el RGPD, puedes solicitarnos el acceso a tus datos, su rectificación, su supresión, la limitación de su tratamiento y una copia en un formato portátil, y puedes oponerte al tratamiento basado en nuestros intereses legítimos. Cuando el tratamiento se base en tu consentimiento, puedes retirarlo en cualquier momento.',
            'Puedes eliminar tu cuenta directamente en cualquier momento, desde la app o en nuestra [página de eliminación de la cuenta](page:deleteAccount). Para ejercer tus demás derechos, escribe a {email} desde la dirección de correo electrónico de tu cuenta. Respondemos en el plazo de un mes y podemos pedirte que confirmes que la dirección es tuya.',
            'También puedes presentar una reclamación ante la Comisión de Protección de Datos de Irlanda (Data Protection Commission, [dataprotection.ie](https://www.dataprotection.ie)) o ante la autoridad de protección de datos de tu lugar de residencia.',
          ],
        },
        {
          id: 'security',
          title: 'Seguridad',
          blocks: [
            'Las conexiones entre la app y nuestro servidor están cifradas. Los códigos de inicio de sesión y los tokens de sesión se almacenan en nuestro servidor solo como hashes. En tu dispositivo, los secretos de tu sesión y de vinculación con tus televisores se guardan en el llavero de iOS en el iPhone y, en Android, se cifran con una clave guardada en el sistema Android Keystore. Ningún sistema es completamente seguro, pero trabajamos para proteger tus datos y solucionar los problemas con rapidez.',
          ],
        },
        {
          id: 'children',
          title: 'Menores',
          blocks: [
            'Telemote no está dirigido a menores de 13 años. Si crees que un menor nos ha facilitado su dirección de correo electrónico, escríbenos y eliminaremos la cuenta.',
          ],
        },
        {
          id: 'website',
          title: 'Este sitio web',
          blocks: [
            'www.telemote.help no utiliza cookies, analítica ni rastreo, y no carga nada de otros sitios web. Nuestro proveedor de alojamiento trata tu dirección IP y los detalles de las solicitudes para servir las páginas y proteger el sitio, y puede conservar registros estándar del servidor durante un tiempo limitado. La página de eliminación de la cuenta envía a nuestro servidor la dirección de correo electrónico y el código que introduces, solo para eliminar tu cuenta.',
          ],
        },
        {
          id: 'changes',
          title: 'Cambios en esta política',
          blocks: [
            'Publicaremos cualquier cambio en esta página con una nueva fecha de entrada en vigor. Si un cambio es relevante para ti, también te lo comunicaremos en la app antes de que entre en vigor.',
          ],
        },
      ],
    },

    terms: {
      title: 'Términos de uso · Telemote',
      description:
        'Términos de uso de Telemote: tu licencia y tu cuenta, las horas gratis y la suscripción anual, los televisores de terceros y tus derechos como consumidor.',
      h1: 'Términos de uso',
      intro:
        'Estos términos se aplican a la app Telemote, a este sitio web y a los servicios en los que se basan, prestados por {publisher}, Irlanda (en adelante, «nosotros»). Al usar Telemote, aceptas estos términos.',
      sections: [
        {
          id: 'agreement',
          title: 'El contrato',
          blocks: [
            'Si descargas Telemote del App Store, tu uso de la app también se rige por el [Contrato de licencia de usuario final estándar de Apple](https://www.apple.com/legal/internet-services/itunes/dev/stdeula/) (el «EULA estándar»). Estos términos lo complementan. Si existe un conflicto entre estos términos y el EULA estándar en relación con la app, prevalece el EULA estándar. Si descargas Telemote de Google Play, el EULA estándar no se aplica, y las [Condiciones de Servicio de Google Play](https://play.google.com/about/play-terms/) rigen tu uso de Google Play, incluida la compra de la suscripción.',
          ],
        },
        {
          id: 'license',
          title: 'Tu licencia y uso aceptable',
          blocks: [
            'Te concedemos una licencia personal, no exclusiva e intransferible para usar Telemote en los dispositivos Apple o Android que poseas o controles, conforme a lo permitido por las reglas de uso del App Store o de Google Play. No puedes:',
            {
              list: [
                'controlar televisores o dispositivos que no tengas permiso para controlar;',
                'hacer un uso indebido de nuestros servidores, por ejemplo, enviando solicitudes automatizadas o excesivas, creando cuentas de forma masiva o intentando eludir el límite de las horas gratis;',
                'copiar, modificar o aplicar ingeniería inversa a la app, salvo en la medida en que la ley lo permita;',
                'usar Telemote de forma contraria a la ley.',
              ],
            },
          ],
        },
        {
          id: 'account',
          title: 'Tu cuenta',
          blocks: [
            'Inicias sesión con una dirección de correo electrónico que controlas y un código de un solo uso. Protege el acceso a tu correo: cualquier persona que pueda leer tus códigos puede iniciar sesión en tu cuenta. Debes tener edad suficiente para aceptar estos términos en tu lugar de residencia o contar con el permiso de tu padre, madre o tutor legal.',
            'Puedes eliminar tu cuenta en cualquier momento desde la app, en Ajustes > Eliminar cuenta, o en nuestra [página de eliminación de la cuenta](page:deleteAccount).',
          ],
        },
        {
          id: 'subscription',
          title: 'Horas gratis y suscripción',
          blocks: [
            {
              list: [
                '**Horas gratis:** las primeras {hours} horas después de tu primer inicio de sesión son gratis, con todas las funciones, una sola vez por dirección de correo electrónico: si eliminas tu cuenta y vuelves a registrarte con la misma dirección, las horas gratis no empiezan de nuevo. Este periodo no es una prueba gratuita del App Store ni de Google Play, y no se cobra nada cuando termina.',
                '**Suscripción:** después de las horas gratis, Telemote requiere una suscripción de renovación automática adquirida a través del App Store en el iPhone o de Google Play en Android. Dura un año y cuesta {price} al año en Estados Unidos. En otros países, el precio lo fija el App Store o Google Play; el precio en tu país, incluidos los impuestos que correspondan, se muestra en la app antes de la compra.',
                '**Pago y renovación:** el pago se carga en tu cuenta de Apple o en tu cuenta de Google Play cuando confirmas la compra. La suscripción se renueva automáticamente cada año hasta que la canceles. En el App Store, cancélala al menos 24 horas antes del final del periodo en curso, porque la renovación se cobra dentro de las 24 horas anteriores al final del periodo; en Google Play, cancélala antes de la fecha de renovación.',
                '**Cancelación:** cancela la suscripción en los ajustes de suscripciones de tu cuenta de Apple o de tu cuenta de Google Play, o desde Gestionar suscripción en la app. En el iPhone: Ajustes > tu nombre > Suscripciones. En Android: app Play Store > icono de tu perfil > Pagos y suscripciones > Suscripciones, o [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions). Conservas el acceso hasta el final del periodo que hayas pagado.',
                '**Reembolsos:** en el App Store, Apple gestiona los pagos y las solicitudes de reembolso conforme a sus propias condiciones, en [reportaproblem.apple.com](https://reportaproblem.apple.com). En Google Play, los reembolsos se rigen por las [políticas de reembolso de Google Play](https://support.google.com/googleplay/answer/2479637). Esto no afecta a los derechos que te reconoce la ley, como el derecho de desistimiento en la UE, cuando sea aplicable.',
                '**Cambios de precio:** si el precio cambia, Apple o Google te informa y, cuando la ley lo exige, te pide tu conformidad antes de la siguiente renovación.',
              ],
            },
          ],
        },
        {
          id: 'third-party-tvs',
          title: 'Televisores de terceros y marcas comerciales',
          blocks: [
            'Telemote funciona con televisores y dispositivos de streaming fabricados por otras empresas, a través de las interfaces que estos ofrecen en tu red local. No controlamos estos dispositivos: un fabricante puede modificar o desactivar una interfaz mediante una actualización de software, y es posible que algunos modelos o prestaciones no funcionen. La página de [Soporte](page:support) indica qué es compatible.',
            'Telemote no está afiliado a Samsung, LG, Roku, Google, Amazon, Sony, Vizio, Philips, Panasonic ni Hisense, ni cuenta con su respaldo. Todas las marcas comerciales pertenecen a sus respectivos titulares y se utilizan únicamente para describir la compatibilidad.',
          ],
        },
        {
          id: 'availability',
          title: 'Disponibilidad y cambios',
          blocks: [
            'Trabajamos para que Telemote sea fiable, pero no podemos garantizar que esté siempre disponible ni libre de errores. Para iniciar sesión se necesita conexión a internet. Podemos mejorar, modificar o eliminar funciones, y mantendremos la finalidad principal de la app, controlar tu televisor, mientras ofrezcamos la suscripción.',
          ],
        },
        {
          id: 'warranty',
          title: 'Garantía',
          blocks: [
            'En la medida en que la ley lo permita, Telemote se ofrece «tal cual», sin más garantías que las que te reconoce la ley. Si eres consumidor en la Unión Europea, tienes una garantía legal de conformidad de los contenidos y servicios digitales con el contrato, y estos términos no la limitan.',
          ],
        },
        {
          id: 'liability',
          title: 'Responsabilidad',
          blocks: [
            'En la medida en que la ley lo permita, no somos responsables de los daños indirectos o derivados, ni de la pérdida de datos o de beneficios, y nuestra responsabilidad total frente a ti se limita al importe que hayas pagado por Telemote en los 12 meses anteriores a la reclamación.',
            'Nada de lo dispuesto en estos términos limita la responsabilidad por muerte o lesiones personales causadas por negligencia, por fraude, por negligencia grave o conducta dolosa, ni ninguna otra responsabilidad que no pueda limitarse conforme a la ley, y nada afecta a los derechos que, como consumidor, te reconoce la legislación imperativa.',
          ],
        },
        {
          id: 'termination',
          title: 'Terminación del contrato',
          blocks: [
            'Puedes dejar de usar Telemote y eliminar tu cuenta en cualquier momento. Podemos suspender o cerrar una cuenta que incumpla estos términos de forma grave o reiterada y, cuando sea posible, te explicaremos el motivo. Eliminar una cuenta no cancela una suscripción facturada por Apple o por Google Play: cancélala en los ajustes de tu cuenta de Apple o en Google Play.',
          ],
        },
        {
          id: 'law',
          title: 'Legislación aplicable',
          blocks: [
            'Estos términos se rigen por la legislación de Irlanda. Si eres consumidor, también conservas la protección que te otorgan las normas imperativas del país en el que resides, y puedes presentar una reclamación ante los tribunales de ese país o de Irlanda.',
          ],
        },
        {
          id: 'changes',
          title: 'Cambios en estos términos',
          blocks: [
            'Podemos actualizar estos términos, por ejemplo, cuando agreguemos funciones o cuando cambie la ley. Publicaremos la nueva versión en esta página con una nueva fecha de entrada en vigor y, si un cambio es relevante para ti, te lo comunicaremos en la app antes de que entre en vigor.',
          ],
        },
        {
          id: 'contact',
          title: 'Contacto',
          blocks: ['¿Tienes preguntas sobre estos términos? Escríbenos a {email}.'],
        },
      ],
    },

    deleteAccount: {
      title: 'Eliminar tu cuenta · Telemote',
      description:
        'Elimina tu cuenta de Telemote desde la app, o en esta página con un código que te enviamos por correo. Qué se elimina, qué no y cómo cancelar tu suscripción.',
      h1: 'Eliminar tu cuenta',
      intro: 'Puedes eliminar tu cuenta de Telemote en cualquier momento: desde la app, o en esta página con un código que te enviamos por correo electrónico.',
      sections: [
        {
          id: 'in-the-app',
          title: 'Elimínala desde la app',
          blocks: [
            {
              steps: [
                'Abre Telemote y toca el botón Ajustes (el engranaje) en la parte superior del control remoto.',
                'En la sección Cuenta, toca **Eliminar cuenta**.',
                'Confirma que quieres eliminar tu cuenta.',
              ],
            },
            'Si tus horas gratis han terminado y se muestra la pantalla de suscripción, también puedes tocar Eliminar cuenta desde ahí.',
          ],
        },
        {
          id: 'on-this-page',
          title: 'Elimínala en esta página',
          blocks: [
            '¿Ya no tienes la app? Introduce la dirección de correo electrónico de tu cuenta. Si existe una cuenta con esa dirección, te enviaremos por correo un código de 6 dígitos que confirma la eliminación.',
            { form: 'deletion' },
          ],
        },
        {
          id: 'what-is-deleted',
          title: 'Qué se elimina',
          blocks: [
            {
              list: [
                'Tu cuenta, tu dirección de correo electrónico, tus sesiones y el estado de tu suscripción en nuestros servidores, de inmediato. Si la app sigue con la sesión iniciada, la cerrará la próxima vez que se conecte.',
                'Los códigos de inicio de sesión y de eliminación pendientes asociados a tu dirección.',
                'Tus registros de compra en RevenueCat, que gestiona las compras por nosotros.',
                'Si la eliminas desde la app: los televisores guardados en ese dispositivo, con sus claves de vinculación. Si la eliminas en esta página, elimina también la app para borrarlos.',
              ],
            },
            'Para que eliminar tu cuenta no dé derecho a nuevas horas gratis, conservamos durante 12 meses, sin vínculo con ningún otro dato, un hash con clave e irreversible de tu dirección de correo electrónico y la fecha de fin de tus horas gratis, y después los eliminamos automáticamente.',
            'Los registros de los eventos de suscripción procesados se conservan hasta 180 días sin ningún vínculo contigo, y los datos eliminados pueden permanecer en las copias de seguridad de nuestra base de datos hasta que estas caduquen, como máximo tres meses después. Los datos de uso y diagnóstico que hayas decidido compartir no están vinculados a tu cuenta; se eliminan automáticamente en un plazo de 12 meses. Apple y Google conservan sus propios registros de compra.',
          ],
        },
        {
          id: 'subscription',
          title: 'Cancela tu suscripción',
          blocks: [
            'Eliminar tu cuenta **no** cancela tu suscripción, porque la factura Apple o Google Play. Para que no se renueve, cancélala donde la compraste:',
            {
              list: [
                '**iPhone:** abre Ajustes, toca tu nombre y luego Suscripciones, elige Telemote y cancélala al menos 24 horas antes de la fecha de renovación.',
                '**Android:** abre la app Play Store, toca el icono de tu perfil y luego Pagos y suscripciones > Suscripciones, elige Telemote y cancélala antes de la fecha de renovación. También puedes cancelarla en [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions).',
              ],
            },
          ],
        },
      ],
      form: {
        noScript:
          'Este formulario necesita JavaScript. Sin él, puedes eliminar tu cuenta desde la app: abre Ajustes y toca **Eliminar cuenta**.',
        emailLabel: 'Dirección de correo electrónico de tu cuenta',
        send: 'Enviarme un código',
        sent:
          'Si existe una cuenta con {address}, acabamos de enviarle un código de 6 dígitos por correo electrónico. Introdúcelo abajo en los próximos 10 minutos.',
        codeLabel: 'Código de 6 dígitos',
        warning:
          'Tu cuenta y sus datos se eliminarán de forma permanente. Esta acción no se puede deshacer. Si tienes una suscripción facturada por Apple o por Google Play, no se cancela automáticamente: cancélala en los ajustes de tu cuenta de Apple o en Google Play.',
        confirm: 'Eliminar mi cuenta',
        hint: '¿No encuentras el correo? Revisa la carpeta de spam o envía un código nuevo.',
        resend: 'Enviar un código nuevo',
        changeEmail: 'Usar otra dirección de correo electrónico',
        done: 'Tu cuenta se ha eliminado',
        doneDetail:
          'Si Telemote sigue en tu teléfono, la app cerrará la sesión la próxima vez que se conecte. Si tienes una suscripción, recuerda [cancelarla](#subscription): eliminar la cuenta no la cancela.',
        messages: {
          resent: 'Si existe una cuenta con esta dirección, le hemos enviado un código nuevo. Solo funciona el código más reciente.',
          resendWait: 'Podrás pedir un código nuevo {when}.',
          invalidEmail: 'Introduce una dirección de correo electrónico válida.',
          noCode: 'Introduce el código de 6 dígitos del correo.',
          invalidCode: 'El código no es correcto. Comprueba el código del último correo que te enviamos y vuelve a intentarlo.',
          lastAttempt: 'El código no es correcto. Te queda un intento; después necesitarás un código nuevo.',
          codeExpired: 'Este código ya no es válido. Envía un código nuevo e introduce el más reciente.',
          tooManyAttempts: 'Demasiados códigos incorrectos, así que este código ya no es válido. Envía un código nuevo.',
          rateLimited: 'Demasiados intentos. Vuelve a intentarlo {when}.',
          emailUnavailable: 'Ahora mismo no podemos enviar correos. Vuelve a intentarlo más tarde o elimina tu cuenta desde la app.',
          network: 'No pudimos conectar con nuestro servidor. Comprueba tu conexión a internet y vuelve a intentarlo.',
          generic: 'Algo ha fallado por nuestra parte. Vuelve a intentarlo en unos minutos.',
        },
      },
    },

    notFound: {
      title: 'Página no encontrada · Telemote',
      h1: 'No encontramos esta página',
      body: 'Puede que el enlace sea antiguo o que la dirección esté mal escrita.',
      home: 'Ir a la página de inicio',
      support: 'Ir a Soporte',
    },
  },
};
