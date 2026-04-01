# 🚶 Walking Together Backend

Backend-сервер для мобильного приложения **Walking Together** — платформы для совместных прогулок, создания маршрутов и поиска спутников.

---

## 🧱 Технологии

* **Ktor** — backend framework
* **Kotlin** — основной язык
* **PostgreSQL** — база данных
* **Exposed** — ORM
* **HikariCP** — пул соединений
* **JWT (Auth0)** — авторизация
* **BCrypt** — хеширование паролей

---

## 🚀 Функциональность (на текущий момент)

### 🔐 Аутентификация

* Регистрация пользователя (`/auth/register`)
* Логин пользователя (`/auth/login`)
* JWT авторизация
* Защищённые эндпоинты

### 👤 Пользователь

* Получение текущего пользователя (`/me`)

---

## 📂 Структура проекта

```
com.walkingtogether
│
├── core
│   ├── database
│   │   └── DatabaseFactory.kt
│   └── security
│       ├── JwtService.kt
│       └── PasswordHasher.kt
│
├── features
│   └── auth
│       ├── AuthRoutes.kt
│       ├── AuthService.kt
│       ├── AuthRepository.kt
│       ├── models
│       │   ├── RegisterRequest.kt
│       │   ├── LoginRequest.kt
│       │   └── AuthResponse.kt
│       └── table
│           └── Users.kt
│
├── plugins
│   ├── Routing.kt
│   ├── Security.kt
│   └── Serialization.kt
│
└── Application.kt
```

---

## ⚙️ Запуск проекта

### 1. Убедись, что запущен PostgreSQL

```sql
CREATE DATABASE walking_db;
CREATE USER walking WITH PASSWORD 'walking123';
GRANT ALL PRIVILEGES ON DATABASE walking_db TO walking;
```

---

### 2. application.conf

```
ktor {
    deployment {
        port = 8080
    }
    application {
        modules = [ com.walkingtogether.ApplicationKt.module ]
    }
}
```

---

### 3. Запуск

Через IntelliJ / Android Studio:

```
Run → ApplicationKt.main()
```

Сервер поднимется на:

```
http://127.0.0.1:8080
```

---

## 🔑 API

### 📌 Регистрация

**POST** `/auth/register`

```json
{
  "email": "test@test.com",
  "password": "123456"
}
```

---

### 📌 Логин

**POST** `/auth/login`

```json
{
  "email": "test@test.com",
  "password": "123456"
}
```

Ответ:

```json
{
  "token": "JWT_TOKEN"
}
```

---

### 📌 Получение текущего пользователя

**GET** `/me`

Header:

```
Authorization: Bearer JWT_TOKEN
```

Ответ:

```json
{
  "userId": 2
}
```

---

## 🔐 Безопасность

* Пароли хешируются через **BCrypt**
* Используется **JWT (HMAC256)**
* Claims:

    * `userId`
* Token expiration: 1 час

---

## ⚠️ Важно

* `issuer` и `audience` в `JwtService` и `Security.kt` должны совпадать
* После изменения JWT настроек нужно заново логиниться
* Перед использованием БД обязательно вызывается `DatabaseFactory.init()`

---

## 🛣 Планы развития

* [ ] Получение профиля пользователя (email, id)
* [ ] Проверка на уникальность email
* [ ] Refresh Token
* [ ] Роли пользователей
* [ ] CRUD маршрутов
* [ ] Поиск пользователей
* [ ] WebSocket для совместных прогулок
* [ ] Интеграция с Android клиентом

---

## 👨‍💻 Автор

Проект разрабатывается в рамках pet-проекта **Walking Together** 🚶‍♂️

---
