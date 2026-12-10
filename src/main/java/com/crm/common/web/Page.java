package com.crm.common.web;

import java.util.List;

public record Page<T>(List<T> items, long total, int page, int size) {}
