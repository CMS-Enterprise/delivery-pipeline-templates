import { afterEach, describe, expect, it } from 'vitest';
import { mount } from '@vue/test-utils';
import App from './App.vue';
import NavBar from './components/NavBar.vue';
import AboutView from './views/AboutView.vue';
import HomeView from './views/HomeView.vue';

describe('App', () => {
  afterEach(() => {
    window.history.replaceState({}, '', '/');
  });

  it('shows the home view first', () => {
    const wrapper = mount(App);
    expect(wrapper.findComponent(HomeView).exists()).toBe(true);
    expect(wrapper.findComponent(AboutView).exists()).toBe(false);
  });

  it('swaps views when NavBar emits navigate', async () => {
    const wrapper = mount(App);

    await wrapper.findComponent(NavBar).vm.$emit('navigate', 'about');
    expect(wrapper.findComponent(AboutView).exists()).toBe(true);
    expect(wrapper.findComponent(HomeView).exists()).toBe(false);

    await wrapper.findComponent(NavBar).vm.$emit('navigate', 'home');
    expect(wrapper.findComponent(HomeView).exists()).toBe(true);
  });

  it('passes the current page down to NavBar', async () => {
    const wrapper = mount(App);
    expect(wrapper.findComponent(NavBar).props('currentPage')).toBe('home');

    await wrapper.findComponent(NavBar).vm.$emit('navigate', 'about');
    expect(wrapper.findComponent(NavBar).props('currentPage')).toBe('about');
  });

  it('keeps the footer visible on every page', async () => {
    const wrapper = mount(App);
    expect(wrapper.get('.footer').text()).toContain('RoboCare Health');

    await wrapper.findComponent(NavBar).vm.$emit('navigate', 'about');
    expect(wrapper.find('.footer').exists()).toBe(true);
  });

  it('shows the about view when loaded at /about', () => {
    window.history.replaceState({}, '', '/about');
    const wrapper = mount(App);
    expect(wrapper.findComponent(AboutView).exists()).toBe(true);
    expect(wrapper.findComponent(NavBar).props('currentPage')).toBe('about');
  });

  it('puts the current page in the URL when navigating', async () => {
    const wrapper = mount(App);

    await wrapper.findComponent(NavBar).vm.$emit('navigate', 'about');
    expect(window.location.pathname).toBe('/about');

    await wrapper.findComponent(NavBar).vm.$emit('navigate', 'home');
    expect(window.location.pathname).toBe('/');
  });

  it('follows the URL on back and forward', async () => {
    const wrapper = mount(App, { attachTo: document.body });
    await wrapper.findComponent(NavBar).vm.$emit('navigate', 'about');

    window.history.replaceState({}, '', '/');
    window.dispatchEvent(new PopStateEvent('popstate'));
    await wrapper.vm.$nextTick();
    expect(wrapper.findComponent(HomeView).exists()).toBe(true);

    wrapper.unmount();
  });
});
