// French content (translated from en.mjs; the English version prevails for the legal pages).

export default {
  meta: {
    price: '3,99 $ US',
    dateLocale: 'fr-FR',
  },

  common: {
    skipLink: 'Aller au contenu principal',
    homeLabel: 'Page d’accueil de Telemote',
    nav: {
      label: 'Menu principal',
      features: 'Fonctionnalités',
      how: 'Comment ça marche',
      pricing: 'Tarif',
      support: 'Assistance',
      getApp: 'Télécharger l’app',
      menu: 'Menu',
    },
    language: {
      label: 'Langue',
      choose: 'Choisissez une langue',
    },
    badges: {
      label: 'Télécharger Telemote',
      appStore: 'Télécharger dans l’App Store',
      googlePlay: 'Disponible sur Google Play',
      comingSoon: 'Bientôt disponible',
    },
    stage: {
      label: 'Telemote sur un téléphone, qui pilote un téléviseur via le Wi-Fi',
      tvName: 'Salon',
      status: 'Connecté',
      ok: 'OK',
      ch: 'CH',
    },
    pageNames: {
      home: 'Accueil',
      support: 'Assistance',
      privacy: 'Politique de confidentialité',
      terms: 'Conditions d’utilisation',
      deleteAccount: 'Supprimer votre compte',
    },
    footer: {
      tagline: 'La télécommande TV universelle pour iPhone.',
      product: 'Produit',
      help: 'Aide',
      legal: 'Informations légales',
      languages: 'Langues',
      faq: 'FAQ',
      contact: 'Contacter l’assistance',
      disclaimer:
        'Telemote n’est pas affilié à Samsung, LG, Roku, Google, Amazon, Sony, Vizio, Philips, Panasonic ou Hisense, ni approuvé par ces sociétés. Toutes les marques appartiennent à leurs propriétaires respectifs.',
      apple:
        'Apple et le logo Apple sont des marques d’Apple Inc., déposées aux États-Unis et dans d’autres pays. App Store est une marque de service d’Apple Inc.',
      google: 'Google Play et le logo Google Play sont des marques de Google LLC.',
      copyright: '© {year} {publisher}. Tous droits réservés.',
    },
    legal: {
      effective: 'En vigueur à compter du {date}',
      translationNotice:
        'Pour votre commodité, cette page est disponible en plusieurs langues. En cas de divergence entre une traduction et la version anglaise, la version anglaise prévaut.',
      englishVersion: 'Lire la version anglaise',
      onThisPage: 'Sur cette page',
      questions: 'Des questions ? Écrivez-nous à {email}.',
      backToTop: 'Retour en haut de page',
    },
  },

  pages: {
    home: {
      title: 'Telemote : télécommande TV universelle pour iPhone',
      description:
        'Votre iPhone devient une télécommande rapide et élégante pour Samsung, LG, Roku, Android TV et Google TV, en Wi-Fi. {hours} h gratuites, puis {price} par an.',
      hero: {
        eyebrow: 'Télécommande TV universelle pour iPhone',
        title: 'Votre téléviseur, au bout des doigts.',
        lead:
          'Telemote fait de votre iPhone une télécommande rapide et élégante pour votre téléviseur connecté. L’app le détecte sur votre Wi-Fi, s’y associe en quelques gestes et met à portée de pouce tous les boutons dont vous avez besoin.',
        note: 'Gratuit pendant {hours} heures après votre connexion, puis {price} par an.',
        secondary: 'Voir comment ça marche',
      },
      brands: {
        title: 'Compatible avec les téléviseurs que vous avez déjà',
        list: ['Samsung', 'LG', 'Roku', 'Android TV', 'Google TV'],
        note:
          'Téléviseurs connectés Samsung à partir de 2016, téléviseurs LG sous webOS, téléviseurs et lecteurs de streaming Roku, ainsi que téléviseurs et appareils de streaming sous Android TV ou Google TV.',
      },
      how: {
        title: 'Comment ça marche',
        intro:
          'Aucun matériel supplémentaire, rien à installer sur le téléviseur. Il suffit que votre iPhone et votre téléviseur soient connectés au même réseau Wi-Fi.',
        steps: [
          {
            title: 'Rejoignez le même Wi-Fi',
            body:
              'Connectez votre iPhone au réseau qu’utilise votre téléviseur. Telemote demande l’accès au réseau local pour pouvoir détecter le téléviseur.',
          },
          {
            title: 'Trouvez votre téléviseur',
            body: 'Les téléviseurs de votre réseau apparaissent d’eux-mêmes. Vous pouvez aussi saisir l’adresse IP de votre téléviseur.',
          },
          {
            title: 'Associez-le une fois pour toutes',
            body:
              'Autorisez la connexion sur le téléviseur ou tapez le code qu’il affiche. Telemote vous guide pas à pas, selon sa marque.',
          },
          {
            title: 'Prenez les commandes',
            body:
              'Naviguez, réglez le volume, changez de chaîne, contrôlez la lecture et plus encore. Les commandes sont envoyées directement à votre téléviseur.',
          },
        ],
      },
      features: {
        title: 'Tout ce qu’une télécommande doit faire',
        intro: 'Une télécommande pensée pour une seule main et conçue pour la rapidité, avec les boutons que vous utilisez chaque jour.',
        items: [
          {
            title: 'La télécommande complète',
            body:
              'Pavé directionnel et OK, Retour, Accueil et Menu, volume et coupure du son, chaînes, marche/arrêt, commandes de lecture et pavé numérique.',
          },
          {
            title: 'Rien que des boutons qui fonctionnent',
            body: 'Telemote n’affiche que les commandes prises en charge par votre téléviseur : chaque bouton que vous voyez sert vraiment à quelque chose.',
          },
          {
            title: 'Trouve votre téléviseur',
            body: 'Les téléviseurs de votre réseau Wi-Fi apparaissent d’eux-mêmes, prêts à être connectés. Ou saisissez une adresse IP.',
          },
          {
            title: 'Association guidée',
            body:
              'Des étapes claires pour chaque marque : autorisez le téléphone sur Samsung, acceptez sur LG, tapez un code sur Android TV et Google TV, modifiez un réglage sur Roku.',
          },
          {
            title: 'Comme une vraie télécommande',
            body:
              'Chaque pression s’accompagne d’un retour haptique net et d’une réponse visuelle. Si une commande échoue, vous le savez aussitôt.',
          },
          {
            title: 'Essayez sans téléviseur',
            body: 'Le téléviseur de démonstration réagit à chaque bouton : découvrez Telemote avant de connecter le vôtre.',
          },
          {
            title: 'Aide intégrée',
            body:
              'Un guide de dépannage passe en revue les causes habituelles selon la marque de votre téléviseur, comme le Wi-Fi, le VPN ou les réglages TV.',
          },
          {
            title: 'Tous vos téléviseurs',
            body: 'Enregistrez les téléviseurs de la maison et passez de l’un à l’autre depuis le menu des téléviseurs.',
          },
          {
            title: 'Allumez le téléviseur',
            body: 'Sortez de veille les téléviseurs qui le permettent, via le réseau et directement depuis votre iPhone.',
          },
          {
            title: 'Parle votre langue',
            body: 'Anglais, français, espagnol, turc et arabe, en mode clair ou sombre.',
          },
        ],
      },
      privacy: {
        title: 'La confidentialité avant tout',
        intro: 'Telemote est une télécommande, pas un marchand de données.',
        points: [
          {
            title: 'Ni publicité ni pistage',
            body: 'Aucune publicité, aucun identifiant publicitaire et aucun pistage d’une app ou d’un site web à l’autre.',
          },
          {
            title: 'Votre compte, une simple adresse e-mail',
            body: 'Connectez-vous avec un code à usage unique envoyé à votre adresse e-mail. Ni mot de passe ni profil.',
          },
          {
            title: 'Les commandes restent chez vous',
            body:
              'Votre iPhone communique directement avec votre téléviseur via votre réseau domestique. Les commandes ne transitent jamais par nos serveurs.',
          },
          {
            title: 'Les données de vos téléviseurs restent sur votre iPhone',
            body: 'Les noms, adresses et clés d’association de vos téléviseurs sont stockés uniquement sur votre appareil, les clés dans le trousseau iOS.',
          },
          {
            title: 'Supprimez votre compte à tout moment',
            body: 'La suppression se fait dans l’app, et les données du compte sont aussitôt effacées de nos serveurs, puis de nos sauvegardes dans un délai de trois mois.',
          },
        ],
        link: 'Lire la politique de confidentialité',
      },
      pricing: {
        title: 'Un prix unique, tout simplement',
        intro: 'Toutes les fonctionnalités incluses. Pas de publicité, une seule formule, aucune mauvaise surprise.',
        plan: 'Abonnement annuel Telemote',
        free: '{hours} heures gratuites',
        freeDetail: 'Votre période gratuite commence à votre première connexion.',
        price: '{price}',
        per: 'par an',
        priceNote: 'Les prix varient selon les pays ; l’app affiche le vôtre avant l’achat.',
        points: [
          'Toutes les fonctionnalités et toutes les mises à jour incluses',
          'Renouvellement chaque année jusqu’à résiliation',
          'Résiliable à tout moment dans les réglages d’abonnement de l’App Store',
          'Rien n’est facturé à la fin des heures gratuites : vous ne vous abonnez que si vous le souhaitez',
        ],
      },
      faq: {
        title: 'Vos questions, nos réponses',
        items: [
          {
            q: 'Quels téléviseurs sont compatibles avec Telemote ?',
            a:
              'Les téléviseurs connectés Samsung à partir de 2016 (Tizen), les téléviseurs connectés LG sous webOS, les téléviseurs et lecteurs de streaming Roku, ainsi que les téléviseurs et appareils de streaming sous Android TV ou Google TV. Votre iPhone et votre téléviseur doivent être connectés au même réseau Wi-Fi.',
          },
          {
            q: 'Ai-je besoin d’un compte ?',
            a:
              'Oui. Vous vous connectez avec votre adresse e-mail et un code à 6 chiffres que nous vous envoyons par e-mail, sans mot de passe. Vos heures gratuites et votre abonnement sont rattachés à votre compte, que vous pouvez supprimer dans l’app à tout moment.',
          },
          {
            q: 'Comment fonctionnent les heures gratuites ?',
            a:
              'Les {hours} premières heures qui suivent votre première connexion sont gratuites, avec toutes les fonctionnalités. Ensuite, Telemote nécessite l’abonnement annuel. Rien n’est facturé automatiquement à la fin des heures gratuites.',
          },
          {
            q: 'Combien coûte Telemote ?',
            a:
              '{price} par an aux États-Unis. Dans les autres pays, les prix sont fixés par l’App Store et affichés dans l’app avant l’achat. L’abonnement se renouvelle chaque année jusqu’à sa résiliation.',
          },
          {
            q: 'Comment résilier ?',
            a:
              'Sur votre iPhone, ouvrez Réglages, touchez votre nom, puis Abonnements, choisissez Telemote et résiliez. Faites-le au moins 24 heures avant la date de renouvellement pour éviter le prochain prélèvement. Vous conservez l’accès jusqu’à la fin de l’année payée.',
          },
          {
            q: 'Telemote a-t-il besoin d’Internet ?',
            a:
              'La connexion à votre compte nécessite Internet. Pour piloter votre téléviseur, votre Wi-Fi domestique suffit : les commandes passent directement de votre iPhone au téléviseur.',
          },
          {
            q: 'Quels iPhone sont compatibles ?',
            a: 'Telemote fonctionne sur iPhone avec iOS {minimumOS} ou version ultérieure.',
          },
          {
            q: 'Quelles données Telemote collecte-t-il ?',
            a:
              'Très peu de données : votre adresse e-mail pour votre compte, le statut de votre abonnement et, lorsque la mesure Apple Ads est activée, l’éventuelle annonce Apple Ads à l’origine de votre installation. Si vous l’acceptez, l’application nous envoie aussi des données d’utilisation et de diagnostic qui ne sont pas liées à votre compte. Aucune publicité, aucun pistage, et les données de vos téléviseurs restent sur votre iPhone. Tous les détails figurent dans la [politique de confidentialité](page:privacy).',
          },
          {
            q: 'Telemote est-il conçu par une marque de téléviseurs ?',
            a:
              'Non. Telemote est une app indépendante, qui n’est pas affiliée à Samsung, LG, Roku, Google ni à aucun autre fabricant de téléviseurs, ni approuvée par eux.',
          },
        ],
        more: 'Plus de réponses sur la page [Assistance](page:support).',
      },
      download: {
        title: 'Téléchargez Telemote',
        body: 'La télécommande TV universelle pour iPhone. Gratuite pendant {hours} heures après votre connexion.',
      },
    },

    support: {
      title: 'Aide et assistance · Telemote',
      description:
        'Obtenez de l’aide pour Telemote : accès au réseau local, association Samsung, LG, Roku et Android TV, allumage du téléviseur, abonnement et compte.',
      h1: 'Comment pouvons-nous vous aider ?',
      intro: 'Les réponses aux questions les plus fréquentes sur Telemote. Vous ne trouvez pas votre réponse ? Écrivez-nous.',
      contact: {
        title: 'Contacter l’assistance',
        body: 'Écrivez-nous à {email} et nous vous répondrons.',
        tips:
          'Indiquez-nous le modèle de votre téléphone, la marque et le modèle de votre téléviseur, ainsi que ce qui s’affiche à l’écran. Cela nous aide à trouver la réponse plus vite.',
      },
      sectionsLabel: 'Rubriques',
      sections: [
        {
          id: 'getting-started',
          title: 'Premiers pas',
          items: [
            {
              q: 'Pourquoi Telemote demande-t-il l’accès au réseau local ?',
              a:
                'Pour trouver votre téléviseur et lui envoyer des commandes, Telemote communique avec les appareils de votre réseau Wi-Fi. Sur iPhone et sur Android 17 ou version ultérieure, votre téléphone vous demande la première fois d’autoriser cet accès, qui sert uniquement aux téléviseurs de votre domicile. Les informations de votre réseau ne quittent jamais votre téléphone.',
            },
            {
              q: 'Je n’ai pas autorisé l’accès au réseau local. Comment l’activer ?',
              a: [
                'La marche à suivre dépend de votre téléphone :',
                {
                  list: [
                    '**iPhone :** ouvrez l’app Réglages, accédez à Confidentialité et sécurité > Réseau local et activez Telemote. Si Réseau local est déjà activé, désactivez-le, puis réactivez-le. Si le problème persiste, redémarrez cet appareil.',
                    '**Android 17 ou version ultérieure :** ouvrez l’application Paramètres, accédez à Applications > Telemote > Autorisations > Appareils à proximité et sélectionnez Autoriser.',
                    '**Android 16 ou version antérieure :** aucune autorisation n’est nécessaire pour accéder à votre réseau local, il n’y a donc rien à activer.',
                  ],
                },
                'Dans Telemote, l’écran de dépannage propose aussi un bouton qui ouvre la page de Telemote dans les réglages du téléphone.',
              ],
            },
            {
              q: 'Mon téléviseur n’apparaît pas dans la liste.',
              a: [
                'Vérifiez les points suivants, puis relancez la recherche :',
                {
                  list: [
                    'Le téléviseur est allumé, ou configuré pour rester connecté en veille.',
                    'Votre téléphone et le téléviseur sont sur le même réseau. Les réseaux invités et les réseaux distincts 2,4 GHz et 5 GHz peuvent les séparer.',
                    'Sur iPhone et iPad, Réseau local est activé pour Telemote. S’il est désactivé ou semble sans effet, suivez les étapes pour iPhone indiquées plus haut, sous « Je n’ai pas autorisé l’accès au réseau local ».',
                    'Votre VPN, si vous en utilisez un, est désactivé ou autorise l’accès au réseau local.',
                    'Votre routeur n’isole pas les appareils les uns des autres (isolation AP ou isolation des clients), une pratique courante sur les réseaux invités.',
                  ],
                },
                'Un téléviseur allumé peut cesser de répondre aux autres appareils du réseau. Un redémarrage règle généralement le problème : sur un téléviseur **Samsung** allumé, maintenez enfoncée la touche Marche/Arrêt de sa propre télécommande jusqu’à ce que l’écran s’éteigne puis se rallume ; pour les **autres marques**, éteignez le téléviseur, débranchez-le pendant une minute, rebranchez-le, puis rallumez-le. Après le redémarrage, attendez jusqu’à deux minutes, puis relancez la recherche.',
                'Si le téléviseur est allumé mais n’apparaît toujours pas dans la liste, touchez Saisir l’adresse IP dans Telemote et saisissez celle du téléviseur. Elle figure dans ses réglages réseau.',
              ],
            },
            {
              q: 'Où trouver l’adresse IP de mon téléviseur ?',
              a: [
                'Dans les réglages réseau du téléviseur :',
                {
                  list: [
                    '**Samsung :** Paramètres > Général > Réseau > État du réseau > Paramètres IP. Sur les modèles 2022 et plus récents : Paramètres > Tous les paramètres > Connexion > Réseau > État du réseau > Paramètres IP.',
                    '**LG :** Tous les paramètres > Général > Réseau, puis Connexion Wi-Fi ou Connexion filaire. Sur les modèles plus anciens, Réseau se trouve directement dans Tous les paramètres.',
                    '**Roku :** Paramètres > Réseau > À propos.',
                    '**Android TV et Google TV :** Paramètres > Réseau et Internet, puis votre réseau. Sur certains modèles : Paramètres > Préférences de l’appareil > À propos > État.',
                  ],
                },
              ],
            },
          ],
        },
        {
          id: 'pairing',
          title: 'Associer votre téléviseur',
          items: [
            {
              q: 'Samsung',
              a: [
                'À la première connexion, votre téléviseur demande s’il doit autoriser ce téléphone. Sélectionnez **Autoriser** avec la télécommande du téléviseur.',
                'Si le téléphone a été refusé, ouvrez sur le téléviseur Paramètres > Général > Gestionnaire de périphériques externes > Gestionnaire de connexion de périphériques > Liste des périphériques, puis autorisez ou supprimez le téléphone et réessayez. Sur les modèles récents, le Gestionnaire de périphériques externes se trouve dans Paramètres > Tous les paramètres > Connexion.',
              ],
            },
            {
              q: 'LG',
              a: [
                'Une demande de votre téléphone s’affiche sur le téléviseur. Sélectionnez **Accepter** avec la télécommande du téléviseur.',
                'Sur les modèles plus anciens, activez d’abord LG Connect Apps dans Paramètres > Réseau. Si vous avez refusé la demande, réessayez et choisissez Accepter.',
              ],
            },
            {
              q: 'Roku',
              a: [
                'Les téléviseurs et lecteurs Roku doivent autoriser le contrôle par les applications mobiles :',
                {
                  steps: [
                    'Appuyez sur la touche Accueil de la télécommande Roku.',
                    'Accédez à Paramètres > Système > Paramètres système avancés > Contrôle par applications mobiles.',
                    'Choisissez Activé. Sur certains modèles, ouvrez d’abord Accès réseau.',
                  ],
                },
                'Si l’option Contrôle par applications mobiles n’apparaît pas, accédez à Paramètres > Système > Paramètres système avancés > Contrôle externe > Accès réseau et choisissez Par défaut. Ne choisissez Permissif que si Par défaut ne fonctionne pas : ce mode permet aussi à des appareils extérieurs à votre réseau domestique de contrôler le téléviseur.',
              ],
            },
            {
              q: 'Android TV et Google TV',
              a: [
                'Votre téléviseur affiche un code. Tapez-le dans Telemote pour l’associer.',
                'Si l’association échoue, vérifiez qu’Android TV Remote Service est activé et à jour : Paramètres > Applications > Voir toutes les applications > Afficher les applications système. Si le téléviseur demande sans cesse une association, ouvrez Android TV Remote Service dans cette même liste, choisissez Effacer le stockage, puis associez-le à nouveau.',
              ],
            },
            {
              q: 'Mon téléviseur a été réinitialisé ou mis à jour et ne répond plus.',
              a:
                'Associez-le à nouveau depuis le menu des téléviseurs de Telemote. Vous devrez accepter sur le téléviseur ou saisir un nouveau code.',
            },
          ],
        },
        {
          id: 'power',
          title: 'Allumer le téléviseur',
          items: [
            {
              q: 'Telemote peut-il allumer mon téléviseur ?',
              a: [
                'Oui, si le téléviseur le permet. La plupart des téléviseurs nécessitent un réglage pour rester joignables en veille :',
                {
                  list: [
                    '**Samsung :** activez Allumer avec le mobile dans Paramètres > Général > Réseau > Paramètres experts (modèles 2022 et plus récents : Paramètres > Tous les paramètres > Connexion > Réseau > Paramètres experts).',
                    '**LG :** activez Allumer via le Wi-Fi dans Tous les paramètres > Général > Appareils > Appareils externes > Allumer la TV avec le mobile (modèles plus anciens : Paramètres > Général > Mobile TV On).',
                    '**Roku TV :** l’option Démarrage rapide de la TV, dans Paramètres > Système > Alimentation, peut garder le téléviseur joignable. Les lecteurs de streaming restent allumés.',
                    '**Android TV et Google TV :** activez Démarrage à distance dans Paramètres > Réseau et Internet. Certains fabricants l’appellent Veille réseau.',
                  ],
                },
              ],
            },
          ],
        },
        {
          id: 'subscription',
          title: 'Abonnement et facturation',
          items: [
            {
              q: 'Que se passe-t-il à la fin de mes heures gratuites ?',
              a:
                'Votre période gratuite dure {hours} heures à compter de votre première connexion et n’est accordée qu’une fois par adresse e-mail. À son terme, Telemote vous demande de vous abonner pour continuer à utiliser la télécommande, et rien n’est facturé automatiquement. Vous pouvez toujours vous déconnecter, supprimer votre compte et consulter les informations légales.',
            },
            {
              q: 'Comment m’abonner ?',
              a:
                'Dans Telemote, ouvrez Réglages et touchez S’abonner, ou abonnez-vous depuis l’écran qui s’affiche à la fin de vos heures gratuites. Le paiement est géré par Apple (sur iPhone) ou par Google Play (sur Android).',
            },
            {
              q: 'Comment restaurer mon abonnement sur un nouveau téléphone ?',
              a:
                'Connectez-vous avec la même adresse e-mail, puis touchez Restaurer les achats sur l’écran d’abonnement ou dans Réglages. Utilisez le compte Apple (sur iPhone) ou le compte Google (sur Android) avec lequel vous avez souscrit l’abonnement.',
            },
            {
              q: 'Comment résilier ou gérer mon abonnement ?',
              a: [
                'Dans Telemote, ouvrez Réglages et touchez Gérer l’abonnement. Vous pouvez aussi résilier dans la boutique où vous avez souscrit :',
                {
                  list: [
                    '**iPhone :** ouvrez Réglages, touchez votre nom, puis Abonnements, et choisissez Telemote. Résiliez au moins 24 heures avant la date de renouvellement pour éviter le prochain prélèvement.',
                    '**Android :** ouvrez l’application Play Store, appuyez sur l’icône de votre profil, puis sur Paiements et abonnements > Abonnements, et choisissez Telemote, ou rendez-vous sur [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions). Résiliez avant la date de renouvellement pour éviter le prochain prélèvement.',
                  ],
                },
                'Vous conservez l’accès jusqu’à la fin de l’année payée.',
              ],
            },
            {
              q: 'Comment obtenir un remboursement ?',
              a:
                'Sur iPhone, Apple gère tous les paiements : les remboursements se demandent donc auprès d’Apple, sur [reportaproblem.apple.com](https://reportaproblem.apple.com), et nous ne pouvons pas effectuer nous-mêmes de remboursement sur l’App Store. Sur Android, les remboursements relèvent des [règles de remboursement de Google Play](https://support.google.com/googleplay/answer/2479637), qui expliquent comment en demander un.',
            },
            {
              q: 'La suppression de mon compte résilie-t-elle mon abonnement ?',
              a:
                'Non. L’abonnement est facturé par Apple ou par Google Play : résiliez-le dans les réglages d’abonnement de votre compte Apple ou de votre compte Google Play, comme indiqué ci-dessus.',
            },
          ],
        },
        {
          id: 'account',
          title: 'Votre compte',
          items: [
            {
              q: 'Je n’ai pas reçu le code de connexion.',
              a:
                'Les codes sont envoyés depuis l’adresse login@telemote.help et restent valables 10 minutes. Vérifiez votre dossier spam ou courrier indésirable, et assurez-vous d’avoir correctement saisi votre adresse. Vous pouvez demander un nouveau code au bout de 60 secondes.',
            },
            {
              q: 'Comment me déconnecter ?',
              a: 'Dans Telemote, ouvrez Réglages et touchez Se déconnecter. Pour vous reconnecter, vous aurez besoin d’un nouveau code envoyé par e-mail.',
            },
            {
              q: 'Comment supprimer mon compte ?',
              a:
                'Dans Telemote, ouvrez Réglages et touchez Supprimer le compte. Vous n’avez plus l’application ? Supprimez votre compte sur la page [Suppression du compte](page:deleteAccount), avec un code que nous vous envoyons par e-mail.',
            },
          ],
        },
      ],
    },

    privacy: {
      title: 'Politique de confidentialité · Telemote',
      description:
        'Comment Telemote traite vos données : un compte limité à une adresse e-mail, ni publicité ni pistage, des données TV gardées sur votre appareil et vos droits RGPD.',
      h1: 'Politique de confidentialité',
      intro:
        'Telemote est une télécommande TV pour iPhone et Android. Nous collectons le moins de données possible : une adresse e-mail pour vous connecter et le statut de votre abonnement. La présente politique explique quelles données nous traitons, pourquoi, et quels choix s’offrent à vous.',
      sections: [
        {
          id: 'who-we-are',
          title: 'Qui sommes-nous ?',
          blocks: [
            'Telemote est édité par {publisher}, développeur indépendant établi en Irlande (« nous »). Nous sommes le responsable du traitement des données personnelles décrites dans la présente politique.',
            'Contact : {email}.',
          ],
        },
        {
          id: 'summary',
          title: 'En bref',
          blocks: [
            {
              list: [
                'Votre compte se résume à votre adresse e-mail. Nous l’utilisons pour vous connecter au moyen de codes à usage unique.',
                'Ni publicité, ni pistage, ni identifiant publicitaire, ni vente de données.',
                'Les noms, adresses et clés d’association de vos téléviseurs restent sur votre appareil.',
                'Les commandes passent directement de votre téléphone à votre téléviseur via votre réseau domestique, jamais par nos serveurs.',
                'Vous pouvez supprimer votre compte à tout moment, dans l’application ou sur notre site web.',
              ],
            },
          ],
        },
        {
          id: 'data-we-process',
          title: 'Ce que nous traitons et pourquoi',
          blocks: [
            { h3: 'Votre compte' },
            'Lorsque vous vous connectez, vous nous communiquez votre adresse e-mail et nous vous envoyons par e-mail un code à 6 chiffres. Nous conservons votre adresse e-mail, la date de création de votre compte, les dates de votre première et de votre dernière connexion, la date de fin de vos heures gratuites et la langue de vos e-mails de connexion.',
            '**Finalités :** créer votre compte, vous connecter, en assurer la sécurité et vous accorder vos heures gratuites. **Base légale :** l’exécution de notre contrat avec vous (article 6, paragraphe 1, point b), du RGPD).',
            { h3: 'Après la suppression de votre compte' },
            'Lorsque vous supprimez votre compte, nous conservons un seul enregistrement pendant 12 mois : un hachage à clé, non réversible, de votre adresse e-mail et la date de fin de vos heures gratuites. Cet enregistrement ne contient ni adresse e-mail, ni identifiant de compte, ni adresse IP, ni données sur vos appareils ou vos téléviseurs ; il ne permet pas de retrouver votre adresse e-mail et n’est lié à aucune autre donnée. Si vous créez un nouveau compte avec la même adresse, vos heures gratuites ne repartent pas de zéro : le nouveau compte conserve l’ancienne date de fin.',
            '**Finalités :** éviter que la suppression du compte suivie d’une nouvelle inscription avec la même adresse e-mail ne donne droit à de nouvelles heures gratuites. **Base légale :** notre intérêt légitime à prévenir l’utilisation abusive des heures gratuites (article 6, paragraphe 1, point f), du RGPD). **Durée de conservation :** 12 mois après la suppression, puis l’enregistrement est supprimé automatiquement. Une question à ce sujet ? Écrivez à {email}.',
            { h3: 'Codes de connexion et sessions' },
            'Les codes de connexion ne sont jamais stockés en clair, mais uniquement sous forme de hachage à clé. Un code est valable 10 minutes, et les enregistrements de codes sont supprimés au bout de 24 heures. Ces enregistrements contiennent également des hachages à clé de votre adresse e-mail et de l’adresse IP qui a demandé le code, que nous utilisons pour limiter les abus. Les codes qui confirment la suppression d’un compte sur notre site web sont traités de la même manière.',
            'Après votre connexion, l’application conserve un jeton de session sur votre appareil : sur iPhone, dans le trousseau iOS ; sur Android, chiffré avec une clé conservée dans le système Android Keystore. Notre serveur en stocke un hachage, ainsi que la plateforme, la version et le numéro de build de l’application qui s’est connectée, et les dates de début et de dernière utilisation de la session.',
            '**Finalités :** maintenir votre connexion en toute sécurité et empêcher les utilisations abusives. **Base légale :** notre contrat avec vous et notre intérêt légitime à protéger le service (article 6, paragraphe 1, point f), du RGPD).',
            { h3: 'Votre abonnement' },
            'Sur iPhone, vous achetez l’abonnement auprès d’Apple, via l’App Store ; sur Android, auprès de Google, via le système de facturation de Google Play. Apple ou Google traite le paiement ; nous n’avons jamais accès à vos informations de paiement. RevenueCat, notre prestataire de gestion des abonnements, reçoit d’Apple ou de Google vos données d’achat et d’abonnement, ainsi que des informations techniques de base sur l’application et votre appareil, et les associe à un identifiant de compte aléatoire, et non à votre adresse e-mail. Notre serveur conserve une copie du statut de votre abonnement (actif ou non, date de fin, renouvellement prévu ou non) ainsi qu’un enregistrement des événements d’abonnement qu’il a traités.',
            '**Finalité :** vous donner accès au service tant que votre abonnement est actif. **Base légale :** notre contrat avec vous.',
            { h3: 'Données de connexion' },
            'Lorsque l’application communique avec notre serveur, votre adresse IP et les détails de la requête sont traités pour fournir la réponse et protéger le service, par exemple en limitant le nombre de requêtes. Nos propres journaux ne contiennent jamais votre adresse e-mail, vos codes, vos jetons ni votre adresse IP. Notre hébergeur conserve des journaux de requêtes standard, qui incluent les adresses IP, pendant une durée limitée.',
            '**Base légale :** notre intérêt légitime à exploiter et à protéger le service.',
            { h3: 'E-mails adressés à l’assistance' },
            'Si vous écrivez à {emailAddress}, nous utilisons votre adresse e-mail et votre message pour vous répondre, et ne les conservons que le temps nécessaire pour vous aider et garder une trace de votre demande.',
            '**Base légale :** notre intérêt légitime à vous répondre, ou notre contrat avec vous lorsque votre message concerne votre compte ou votre abonnement.',
            { h3: 'Mesure des installations via Apple Ads' },
            'Ceci ne concerne que l’application pour iPhone. Lorsque la mesure Apple Ads est activée, l’application obtient un jeton du framework AdServices d’Apple, et RevenueCat transmet ce jeton à Apple. Apple indique alors si vous avez installé Telemote à partir d’une annonce Apple Ads et, le cas échéant, fournit des informations sur cette annonce, comme les identifiants de sa campagne, de son groupe d’annonces et de son mot-clé. RevenueCat conserve cette réponse avec vos données d’achat, sous votre identifiant de compte aléatoire. L’application pour Android n’effectue aucune mesure publicitaire. Telemote n’utilise pas l’identifiant publicitaire de votre appareil (l’IDFA sur iPhone, l’identifiant publicitaire Google sur Android), ne vous suit pas à travers d’autres applications ou sites web et n’affiche aucune publicité.',
            '**Finalités :** savoir si nos annonces sur l’App Store sont efficaces. **Base légale :** dans l’Espace économique européen, au Royaume-Uni et en Suisse, votre consentement (article 6, paragraphe 1, point a), du RGPD) ; ailleurs, notre intérêt légitime à mesurer l’efficacité de notre propre marketing (article 6, paragraphe 1, point f), du RGPD).',
            '**Votre choix :** si le pays de votre compte App Store se trouve dans l’Espace économique européen, au Royaume-Uni ou en Suisse, ou si l’application ne peut pas déterminer ce pays, l’application vous demande une seule fois votre consentement et ne mesure rien sans lui. Ailleurs, la mesure est activée, sauf si vous la désactivez. Pour modifier votre choix à tout moment, ouvrez Réglages dans Telemote et activez ou désactivez **Mesure Apple Ads** dans la section Confidentialité. Si vous la désactivez, la mesure s’arrête pour la suite ; un jeton déjà transmis ne peut pas être récupéré.',
            { h3: 'Données d’utilisation et de diagnostic' },
            'L’application vous demande une seule fois, lors de sa configuration, si vous souhaitez partager avec nous des données d’utilisation et de diagnostic. Elle pose la question dans tous les pays, et le partage reste désactivé tant que vous ne l’avez pas accepté : avant votre réponse, et si vous refusez, l’application n’enregistre et n’envoie aucune donnée d’utilisation ni de diagnostic. Si vous acceptez, elle envoie à notre serveur :',
            {
              list: [
                '**Événements d’utilisation :** de brefs enregistrements de ce qui se passe dans l’application, par exemple la réussite ou l’échec d’une association avec un téléviseur (avec la marque du téléviseur et la durée de l’association ou le type d’erreur), l’échec d’une commande, l’affichage de l’écran d’abonnement ou la finalisation d’un achat. Ils contiennent aussi des informations techniques comme la version de l’application, la version d’iOS ou d’Android et la langue de l’application.',
                '**Rapports de diagnostic :** des rapports sur les plantages, les blocages et les performances de l’application (sur iPhone, iOS les prépare pour l’application via MetricKit). Ils contiennent des informations techniques comme la version de l’application, la version d’iOS ou d’Android, le modèle de l’appareil et l’endroit du code de l’application où un problème est survenu. Avant d’envoyer un rapport, l’application en supprime le texte des éventuels messages d’erreur.',
              ],
            },
            'Ces données ne contiennent jamais votre adresse e-mail, ni adresse IP ou MAC, ni nom de réseau Wi-Fi ou d’appareil, ni le nom, le modèle ou l’identifiant de vos téléviseurs. Notre serveur les enregistre sans votre identifiant de compte, sans adresse IP et sans aucun identifiant d’appareil : elles ne sont donc pas liées à vous.',
            '**Finalités :** détecter et corriger les plantages, et rendre l’association et les connexions plus fiables. **Base légale :** votre consentement (article 6, paragraphe 1, point a), du RGPD). **Durée de conservation :** les événements d’utilisation sont supprimés automatiquement 12 mois après leur réception, les rapports de diagnostic au bout de 90 jours.',
            '**Votre choix :** pour modifier votre réponse à tout moment, ouvrez Réglages dans Telemote et activez ou désactivez l’option **Partager les données d’utilisation et de diagnostic** dans la section Confidentialité. Si vous désactivez le partage, il cesse à partir de ce moment, et les événements d’utilisation encore en attente sur votre appareil sont supprimés. Les données qui nous sont déjà parvenues ne sont pas liées à vous : nous ne pouvons donc pas retrouver les vôtres pour vous en remettre une copie ou les supprimer ; elles sont supprimées selon les durées indiquées ci-dessus. Ce choix est indépendant de la mesure Apple Ads.',
            'Hormis la mesure des installations via Apple Ads décrite ci-dessus, Telemote ne contient aucun logiciel publicitaire ni aucun logiciel d’analyse tiers : les événements d’utilisation et les rapports de diagnostic sont envoyés uniquement à notre propre serveur. Par ailleurs, si vous activez le partage avec les développeurs d’apps dans les réglages de votre iPhone, Apple peut partager avec nous des rapports de plantage et des statistiques d’utilisation, conformément à sa propre politique de confidentialité. De même, si vous autorisez votre appareil Android à partager des données d’utilisation et de diagnostic avec Google, Google peut nous communiquer, via Google Play, des rapports de plantage et des statistiques de performances de l’application, conformément à sa propre politique de confidentialité.',
          ],
        },
        {
          id: 'on-your-device',
          title: 'Ce qui reste sur votre appareil',
          blocks: [
            'Les téléviseurs que vous enregistrez, avec leurs noms, adresses réseau et adresses matérielles, ainsi que les clés, jetons et certificats utilisés pour les associer, sont stockés uniquement sur votre appareil et ne nous sont jamais transmis. Sur iPhone, les secrets d’association sont conservés dans le trousseau iOS. Sur Android, ils sont chiffrés avec une clé conservée dans le système Android Keystore, et l’application désactive la sauvegarde de ses données : rien ne se retrouve donc dans les sauvegardes Google.',
            'Sur iPhone, Telemote utilise l’autorisation d’accès au réseau local uniquement pour trouver et contrôler les téléviseurs de votre domicile. Sur Android, l’application utilise l’accès à Internet et au réseau, avec la multidiffusion Wi-Fi pour découvrir les téléviseurs ; sur Android 17 ou version ultérieure, elle demande aussi l’accès à votre réseau local (appelé Appareils à proximité dans les paramètres d’Android), qu’elle utilise uniquement pour trouver et contrôler vos téléviseurs, et jamais pour déterminer votre position. Les commandes passent directement de votre téléphone à votre téléviseur ; le nom de votre réseau Wi-Fi et les autres informations réseau ne nous sont jamais transmis. Votre téléviseur et les services de son fabricant traitent les données conformément à la politique de confidentialité de ce fabricant.',
          ],
        },
        {
          id: 'what-we-dont-do',
          title: 'Ce que nous ne faisons pas',
          blocks: [
            {
              list: [
                'Nous n’affichons aucune publicité et n’utilisons aucun identifiant publicitaire : l’application ne vous demande donc jamais l’autorisation de suivre vos activités.',
                'Nous ne vendons ni ne louons vos données, et ne les partageons pas à des fins publicitaires.',
                'Nous n’établissons pas de profil vous concernant et ne prenons aucune décision automatisée produisant des effets juridiques à votre égard ou vous affectant de manière significative de façon similaire.',
              ],
            },
          ],
        },
        {
          id: 'providers',
          title: 'Prestataires de services',
          blocks: [
            'Les prestataires suivants traitent des données personnelles pour notre compte, en qualité de sous-traitants et en vertu d’accords de traitement des données, uniquement pour fournir leur service :',
            {
              table: {
                head: ['Prestataire', 'Rôle', 'Données', 'Localisation'],
                rows: [
                  ['Railway', 'Héberge notre serveur, notre base de données et ce site web', 'Données de compte, de session et d’abonnement ; événements d’utilisation et rapports de diagnostic ; journaux de requêtes', 'États-Unis (US West)'],
                  ['Resend', 'Envoie les e-mails contenant vos codes de connexion et de suppression, et reçoit les e-mails adressés à l’assistance', 'Adresse e-mail, e-mails contenant vos codes, e-mails adressés à l’assistance et journaux de distribution', 'Union européenne (Irlande)'],
                  ['RevenueCat', 'Gère le statut des abonnements et, sur iPhone, mesure les installations via Apple Ads', 'Identifiant de compte aléatoire, données d’achat, informations de base sur l’application et l’appareil et, sur iPhone, jeton et informations d’installation Apple Ads', 'États-Unis'],
                ],
              },
            },
            'Apple vend l’abonnement sur l’App Store, traite votre paiement et exploite Apple Ads ; Google vend l’abonnement sur Google Play et traite votre paiement. Chacune de ces sociétés agit en qualité de responsable du traitement indépendant, conformément à sa propre politique de confidentialité.',
          ],
        },
        {
          id: 'transfers',
          title: 'Transferts internationaux',
          blocks: [
            'Notre serveur et notre base de données sont hébergés aux États-Unis, et certains de nos prestataires y sont établis. Lorsque des données personnelles sont transférées hors de l’Espace économique européen, nous nous appuyons sur les garanties prévues par le RGPD, telles que les clauses contractuelles types de la Commission européenne intégrées aux accords de traitement des données de nos prestataires, ou une décision d’adéquation lorsqu’il en existe une. Vous pouvez nous demander plus d’informations.',
          ],
        },
        {
          id: 'retention',
          title: 'Durées de conservation',
          blocks: [
            {
              list: [
                '**Données de compte :** jusqu’à la suppression de votre compte.',
                '**Enregistrement conservé après la suppression d’un compte :** 12 mois après la suppression, puis il est supprimé automatiquement.',
                '**Codes de connexion et de suppression :** valables 10 minutes ; les enregistrements sont supprimés au bout de 24 heures.',
                '**Sessions :** une session expire après 90 jours sans utilisation ; les jetons expirés sont supprimés, et les enregistrements des sessions terminées le sont au bout de 30 jours.',
                '**Statut de l’abonnement :** jusqu’à la suppression de votre compte. Les enregistrements des événements d’abonnement traités sont conservés 180 jours et perdent tout lien avec vous lorsque vous supprimez votre compte.',
                '**Événements d’utilisation et rapports de diagnostic :** les événements d’utilisation sont supprimés automatiquement 12 mois après leur réception, les rapports de diagnostic au bout de 90 jours.',
                '**Sauvegardes :** notre base de données est sauvegardée automatiquement. Les données supprimées peuvent subsister dans les sauvegardes jusqu’à leur expiration, soit au plus tard trois mois après.',
              ],
            },
            'RevenueCat conserve les données d’achat et les informations d’installation Apple Ads sous votre identifiant de compte aléatoire. Lorsque vous supprimez votre compte, nous les faisons également supprimer par RevenueCat.',
          ],
        },
        {
          id: 'your-rights',
          title: 'Vos droits',
          blocks: [
            'En vertu du RGPD, vous pouvez nous demander l’accès à vos données, leur rectification, leur effacement, la limitation de leur traitement et une copie dans un format portable, et vous pouvez vous opposer aux traitements fondés sur nos intérêts légitimes. Lorsque nous nous fondons sur votre consentement, vous pouvez le retirer à tout moment.',
            'Vous pouvez supprimer vous-même votre compte à tout moment, dans l’application ou sur notre [page de suppression du compte](page:deleteAccount). Pour exercer vos autres droits, écrivez à {email} depuis l’adresse e-mail de votre compte. Nous répondons dans un délai d’un mois et pouvons vous demander de confirmer que cette adresse vous appartient.',
            'Vous pouvez également introduire une réclamation auprès de la Commission de protection des données (Data Protection Commission) en Irlande ([dataprotection.ie](https://www.dataprotection.ie)) ou auprès de l’autorité de protection des données de votre lieu de résidence.',
          ],
        },
        {
          id: 'security',
          title: 'Sécurité',
          blocks: [
            'Les connexions entre l’application et notre serveur sont chiffrées. Les codes de connexion et les jetons de session ne sont stockés sur notre serveur que sous forme de hachages. Sur votre appareil, vos secrets de session et d’association avec vos téléviseurs sont conservés dans le trousseau iOS sur iPhone et, sur Android, chiffrés avec une clé conservée dans le système Android Keystore. Aucun système n’est parfaitement sûr, mais nous nous efforçons de protéger vos données et de corriger rapidement les problèmes.',
          ],
        },
        {
          id: 'children',
          title: 'Enfants',
          blocks: [
            'Telemote n’est pas destiné aux enfants de moins de 13 ans. Si vous pensez qu’un enfant nous a communiqué son adresse e-mail, écrivez-nous et nous supprimerons le compte.',
          ],
        },
        {
          id: 'website',
          title: 'Ce site web',
          blocks: [
            'Le site www.telemote.help n’utilise ni cookies, ni outils d’analyse, ni pistage, et ne charge aucun contenu provenant d’autres sites web. Notre hébergeur traite votre adresse IP et les détails de vos requêtes pour fournir les pages et protéger le site, et peut conserver des journaux de serveur standard pendant une durée limitée. La page de suppression du compte envoie l’adresse e-mail et le code que vous saisissez à notre serveur, uniquement pour supprimer votre compte.',
          ],
        },
        {
          id: 'changes',
          title: 'Modifications de la présente politique',
          blocks: [
            'Nous publierons toute modification sur cette page, avec une nouvelle date d’entrée en vigueur. Si une modification est importante pour vous, nous vous en informerons également dans l’application avant son entrée en vigueur.',
          ],
        },
      ],
    },

    terms: {
      title: 'Conditions d’utilisation · Telemote',
      description:
        'Conditions d’utilisation de Telemote : licence et compte, heures gratuites et abonnement annuel, téléviseurs tiers et vos droits de consommateur.',
      h1: 'Conditions d’utilisation',
      intro:
        'Les présentes conditions s’appliquent à l’application Telemote, à ce site web et aux services associés, fournis par {publisher}, Irlande (« nous »). En utilisant Telemote, vous les acceptez.',
      sections: [
        {
          id: 'agreement',
          title: 'Le contrat',
          blocks: [
            'Si vous téléchargez Telemote depuis l’App Store, le [Contrat de licence utilisateur final des applications sous licence](https://www.apple.com/legal/internet-services/itunes/dev/stdeula/) d’Apple (le « CLUF standard ») s’applique également à votre utilisation de l’application. Les présentes conditions le complètent. En cas de contradiction entre les présentes conditions et le CLUF standard concernant l’application, le CLUF standard prévaut. Si vous téléchargez Telemote depuis Google Play, le CLUF standard ne s’applique pas, et les [Conditions d’utilisation de Google Play](https://play.google.com/about/play-terms/) régissent votre utilisation de Google Play, y compris l’achat de l’abonnement.',
          ],
        },
        {
          id: 'license',
          title: 'Votre licence et les règles d’utilisation',
          blocks: [
            'Nous vous concédons une licence personnelle, non exclusive et non transférable d’utilisation de Telemote sur les appareils Apple ou Android dont vous êtes propriétaire ou que vous contrôlez, dans la mesure permise par les règles d’utilisation de l’App Store ou de Google Play. Il vous est interdit de :',
            {
              list: [
                'contrôler des téléviseurs ou des appareils que vous n’avez pas le droit de contrôler ;',
                'utiliser nos serveurs de manière abusive, par exemple en envoyant des requêtes automatisées ou excessives, en créant des comptes en masse ou en tentant de contourner la limite des heures gratuites ;',
                'copier ou modifier l’application, ou en faire l’ingénierie inverse, sauf dans la mesure où la loi le permet ;',
                'utiliser Telemote en violation de la loi.',
              ],
            },
          ],
        },
        {
          id: 'account',
          title: 'Votre compte',
          blocks: [
            'Vous vous connectez avec une adresse e-mail dont vous avez le contrôle et un code à usage unique. Protégez l’accès à votre messagerie : toute personne en mesure de lire vos codes peut se connecter à votre compte. Vous devez avoir l’âge requis pour accepter les présentes conditions là où vous résidez, ou disposer de l’autorisation d’un parent ou d’un tuteur.',
            'Vous pouvez supprimer votre compte à tout moment dans l’application, via Réglages > Supprimer le compte, ou sur notre [page de suppression du compte](page:deleteAccount).',
          ],
        },
        {
          id: 'subscription',
          title: 'Heures gratuites et abonnement',
          blocks: [
            {
              list: [
                '**Heures gratuites :** les {hours} premières heures suivant votre première connexion sont gratuites, avec toutes les fonctionnalités, une seule fois par adresse e-mail : si vous supprimez votre compte et en créez un nouveau avec la même adresse, les heures gratuites ne repartent pas de zéro. Il ne s’agit pas d’un essai gratuit de l’App Store ou de Google Play, et rien n’est facturé à la fin de cette période.',
                '**Abonnement :** à l’issue des heures gratuites, Telemote nécessite un abonnement à renouvellement automatique souscrit via l’App Store sur iPhone ou via Google Play sur Android. Il dure un an et coûte {price} par an aux États-Unis. Dans les autres pays, le prix est fixé par l’App Store ou Google Play ; le prix applicable dans votre pays, taxes éventuelles comprises, est affiché dans l’application avant l’achat.',
                '**Paiement et renouvellement :** le paiement est débité de votre compte Apple ou de votre compte Google Play lors de la confirmation de l’achat. L’abonnement se renouvelle automatiquement chaque année jusqu’à sa résiliation. Sur l’App Store, résiliez-le au moins 24 heures avant la fin de la période en cours, car le renouvellement est facturé dans les 24 heures précédant la fin de la période ; sur Google Play, résiliez-le avant la date de renouvellement.',
                '**Résiliation :** résiliez l’abonnement dans les réglages d’abonnement de votre compte Apple ou de votre compte Google Play, ou via Gérer l’abonnement dans l’application. Sur iPhone : Réglages > votre nom > Abonnements. Sur Android : application Play Store > icône de votre profil > Paiements et abonnements > Abonnements, ou [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions). Vous conservez l’accès jusqu’à la fin de la période payée.',
                '**Remboursements :** pour l’App Store, Apple traite les paiements et les demandes de remboursement selon ses propres conditions, sur [reportaproblem.apple.com](https://reportaproblem.apple.com). Pour Google Play, les remboursements relèvent des [règles de remboursement de Google Play](https://support.google.com/googleplay/answer/2479637). Cela ne porte pas atteinte aux droits que vous tenez de la loi, tels que le droit de rétractation dans l’Union européenne, lorsqu’il s’applique.',
                '**Modifications de prix :** en cas de changement de prix, Apple ou Google vous en informe et, lorsque la loi l’exige, vous demande votre accord avant le prochain renouvellement.',
              ],
            },
          ],
        },
        {
          id: 'third-party-tvs',
          title: 'Téléviseurs tiers et marques',
          blocks: [
            'Telemote fonctionne avec des téléviseurs et des appareils de streaming fabriqués par d’autres sociétés, au moyen des interfaces qu’ils proposent sur votre réseau local. Nous n’avons aucun contrôle sur ces appareils : un fabricant peut modifier ou désactiver une interface lors d’une mise à jour logicielle, et certains modèles ou certaines fonctionnalités peuvent ne pas fonctionner. La page [Assistance](page:support) indique ce que nous prenons en charge.',
            'Telemote n’est pas affilié à Samsung, LG, Roku, Google, Amazon, Sony, Vizio, Philips, Panasonic ou Hisense, ni approuvé par ces sociétés. Toutes les marques appartiennent à leurs propriétaires respectifs et ne sont citées que pour indiquer la compatibilité.',
          ],
        },
        {
          id: 'availability',
          title: 'Disponibilité et évolutions',
          blocks: [
            'Nous nous efforçons d’assurer la fiabilité de Telemote, mais nous ne pouvons pas garantir qu’il sera toujours disponible ni exempt d’erreurs. La connexion au compte nécessite un accès à Internet. Nous pouvons améliorer, modifier ou supprimer des fonctionnalités, et nous maintiendrons la fonction essentielle de l’application, à savoir le contrôle de votre téléviseur, aussi longtemps que nous proposerons l’abonnement.',
          ],
        },
        {
          id: 'warranty',
          title: 'Garantie',
          blocks: [
            'Dans la mesure permise par la loi, Telemote est fourni « en l’état », sans autres garanties que celles que vous accorde la loi. Si vous êtes un consommateur dans l’Union européenne, vous bénéficiez de la garantie légale de conformité des contenus et services numériques au contrat, et les présentes conditions ne la limitent pas.',
          ],
        },
        {
          id: 'liability',
          title: 'Responsabilité',
          blocks: [
            'Dans la mesure permise par la loi, notre responsabilité ne saurait être engagée au titre des dommages indirects ou consécutifs, ni des pertes de données ou de bénéfices, et notre responsabilité totale envers vous est limitée au montant que vous avez payé pour Telemote au cours des 12 mois précédant la réclamation.',
            'Aucune disposition des présentes conditions ne limite la responsabilité en cas de décès ou de dommage corporel causé par une négligence, en cas de fraude, de faute lourde ou de faute intentionnelle, ni aucune autre responsabilité qui ne peut être limitée en vertu de la loi, et rien dans les présentes ne porte atteinte aux droits impératifs dont vous bénéficiez en tant que consommateur.',
          ],
        },
        {
          id: 'termination',
          title: 'Fin du contrat',
          blocks: [
            'Vous pouvez cesser d’utiliser Telemote et supprimer votre compte à tout moment. Nous pouvons suspendre ou fermer un compte qui enfreint gravement ou de manière répétée les présentes conditions, et vous en indiquerons le motif dans la mesure du possible. La suppression d’un compte ne résilie pas un abonnement facturé par Apple ou par Google Play : résiliez-le dans les réglages de votre compte Apple ou dans Google Play.',
          ],
        },
        {
          id: 'law',
          title: 'Droit applicable',
          blocks: [
            'Les présentes conditions sont régies par le droit irlandais. Si vous êtes un consommateur, vous conservez également la protection des dispositions impératives de la loi du pays où vous résidez, et vous pouvez saisir les tribunaux de ce pays ou ceux d’Irlande.',
          ],
        },
        {
          id: 'changes',
          title: 'Modifications des présentes conditions',
          blocks: [
            'Nous pouvons mettre à jour les présentes conditions, par exemple lorsque nous ajoutons des fonctionnalités ou que la loi évolue. Nous publierons la nouvelle version sur cette page avec une nouvelle date d’entrée en vigueur et, si une modification est importante pour vous, nous vous en informerons dans l’application avant son entrée en vigueur.',
          ],
        },
        {
          id: 'contact',
          title: 'Contact',
          blocks: ['Des questions sur les présentes conditions ? Écrivez à {email}.'],
        },
      ],
    },

    deleteAccount: {
      title: 'Supprimer votre compte · Telemote',
      description:
        'Supprimez votre compte Telemote dans l’app, ou sur cette page avec un code reçu par e-mail. Ce qui est supprimé ou non, et comment résilier votre abonnement.',
      h1: 'Supprimer votre compte',
      intro: 'Vous pouvez supprimer votre compte Telemote à tout moment : dans l’application, ou sur cette page avec un code que nous vous envoyons par e-mail.',
      sections: [
        {
          id: 'in-the-app',
          title: 'Suppression dans l’application',
          blocks: [
            {
              steps: [
                'Ouvrez Telemote et touchez le bouton Réglages (la roue dentée) en haut de la télécommande.',
                'Dans la section Compte, touchez **Supprimer le compte**.',
                'Confirmez que vous souhaitez supprimer votre compte.',
              ],
            },
            'Si vos heures gratuites sont écoulées et que l’écran d’abonnement s’affiche, vous pouvez également y toucher Supprimer le compte.',
          ],
        },
        {
          id: 'on-this-page',
          title: 'Suppression sur cette page',
          blocks: [
            'Vous n’avez plus l’application ? Saisissez l’adresse e-mail de votre compte. Si un compte existe pour cette adresse, nous vous envoyons par e-mail un code à 6 chiffres qui confirme la suppression.',
            { form: 'deletion' },
          ],
        },
        {
          id: 'what-is-deleted',
          title: 'Ce qui est supprimé',
          blocks: [
            {
              list: [
                'Votre compte, votre adresse e-mail, vos sessions et le statut de votre abonnement sur nos serveurs, immédiatement. Une application encore connectée est déconnectée lors de son prochain échange avec nos serveurs.',
                'Les codes de connexion et de suppression en attente pour votre adresse.',
                'Vos données d’achat chez RevenueCat, qui gère les achats pour notre compte.',
                'Si vous supprimez le compte dans l’application : les téléviseurs enregistrés sur cet appareil, avec leurs clés d’association. Après une suppression sur cette page, supprimez l’application pour les effacer.',
              ],
            },
            'Pour que la suppression de votre compte ne donne pas droit à de nouvelles heures gratuites, nous conservons pendant 12 mois, sans lien avec aucune autre donnée, un hachage à clé non réversible de votre adresse e-mail et la date de fin de vos heures gratuites, puis nous les supprimons automatiquement.',
            'Les enregistrements des événements d’abonnement traités sont conservés jusqu’à 180 jours sans aucun lien avec vous, et les données supprimées peuvent subsister dans les sauvegardes de notre base de données jusqu’à leur expiration, soit au plus tard trois mois après. Les données d’utilisation et de diagnostic que vous avez choisi de partager ne sont pas liées à votre compte ; elles sont supprimées automatiquement dans un délai de 12 mois. Apple et Google conservent leurs propres données d’achat.',
          ],
        },
        {
          id: 'subscription',
          title: 'Résilier votre abonnement',
          blocks: [
            'La suppression de votre compte ne résilie **pas** votre abonnement, car celui-ci est facturé par Apple ou par Google Play. Pour en arrêter le renouvellement, résiliez-le là où vous l’avez souscrit :',
            {
              list: [
                '**iPhone :** ouvrez Réglages, touchez votre nom, puis Abonnements, choisissez Telemote et résiliez, au moins 24 heures avant la date de renouvellement.',
                '**Android :** ouvrez l’application Play Store, appuyez sur l’icône de votre profil, puis sur Paiements et abonnements > Abonnements, choisissez Telemote et résiliez, avant la date de renouvellement. Vous pouvez aussi résilier sur [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions).',
              ],
            },
          ],
        },
      ],
      form: {
        noScript:
          'Ce formulaire nécessite JavaScript. Sans JavaScript, vous pouvez toujours supprimer votre compte dans l’application : ouvrez Réglages et touchez **Supprimer le compte**.',
        emailLabel: 'Adresse e-mail de votre compte',
        send: 'Recevoir un code par e-mail',
        sent:
          'Si un compte existe pour {address}, nous venons de lui envoyer un code à 6 chiffres par e-mail. Saisissez-le ci-dessous dans les 10 minutes.',
        codeLabel: 'Code à 6 chiffres',
        warning:
          'Votre compte et ses données seront définitivement supprimés. Cette action est irréversible. Un abonnement facturé par Apple ou par Google Play n’est pas résilié automatiquement : résiliez-le dans les réglages de votre compte Apple ou dans Google Play.',
        confirm: 'Supprimer mon compte',
        hint:
          'Vous ne trouvez pas l’e-mail ? Vérifiez votre dossier de courrier indésirable, ou envoyez un nouveau code.',
        resend: 'Envoyer un nouveau code',
        changeEmail: 'Utiliser une autre adresse e-mail',
        done: 'Votre compte a été supprimé',
        doneDetail:
          'Si Telemote est encore sur votre téléphone, l’app vous déconnectera la prochaine fois qu’elle contactera nos serveurs. Si vous avez un abonnement, pensez à le [résilier](#subscription) : la suppression du compte ne le résilie pas.',
        messages: {
          resent: 'Si un compte existe pour cette adresse, nous lui avons envoyé un nouveau code. Seul le code le plus récent est valable.',
          resendWait: 'Vous pourrez demander un nouveau code {when}.',
          invalidEmail: 'Saisissez une adresse e-mail valide.',
          noCode: 'Saisissez le code à 6 chiffres reçu par e-mail.',
          invalidCode: 'Ce code est incorrect. Vérifiez le code du dernier e-mail que nous vous avons envoyé, puis réessayez.',
          lastAttempt: 'Ce code est incorrect. Il vous reste un essai ; ensuite, il vous faudra un nouveau code.',
          codeExpired: 'Ce code n’est plus valable. Envoyez un nouveau code et saisissez le plus récent.',
          tooManyAttempts: 'Trop de codes erronés : ce code n’est plus valable. Envoyez un nouveau code.',
          rateLimited: 'Trop de tentatives. Réessayez {when}.',
          emailUnavailable: 'Nous ne pouvons pas envoyer d’e-mails pour le moment. Réessayez plus tard, ou supprimez votre compte dans l’application.',
          network: 'Impossible de joindre notre serveur. Vérifiez votre connexion Internet, puis réessayez.',
          generic: 'Un problème est survenu de notre côté. Réessayez dans quelques minutes.',
        },
      },
    },

    notFound: {
      title: 'Page introuvable · Telemote',
      h1: 'Cette page est introuvable',
      body: 'Le lien est peut-être obsolète, ou l’adresse mal saisie.',
      home: 'Aller à la page d’accueil',
      support: 'Accéder à l’assistance',
    },
  },
};
