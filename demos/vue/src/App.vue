<script setup lang="ts">
import NavBar from "./components/NavBar.vue";
import HomeView from "./views/HomeView.vue";
import AboutView from "./views/AboutView.vue";
import { onMounted, onUnmounted, ref } from "vue";

type Page = "home" | "about";

// The page follows the URL path, so /about loads the About view directly (nginx
// serves index.html for every path) and the back button works.
const paths: Record<Page, string> = { home: "/", about: "/about" };

function pageFor(pathname: string): Page {
  return pathname.replace(/\/+$/, "") === paths.about ? "about" : "home";
}

const currentPage = ref<Page>(
  typeof window === "undefined" ? "home" : pageFor(window.location.pathname),
);

function navigate(page: Page) {
  if (page !== currentPage.value) {
    window.history.pushState({}, "", paths[page]);
  }
  currentPage.value = page;
}

function onPopState() {
  currentPage.value = pageFor(window.location.pathname);
}

onMounted(() => window.addEventListener("popstate", onPopState));
onUnmounted(() => window.removeEventListener("popstate", onPopState));
</script>

<template>
  <NavBar
    :current-page="currentPage"
    @navigate="navigate"
  />
  <main class="container">
    <HomeView v-if="currentPage === 'home'" />
    <AboutView v-else />
  </main>
  <footer class="footer">
    <div class="container">
      <p>&copy; 2026 RoboCare Health. Advancing healthcare through robotics.</p>
    </div>
  </footer>
</template>
