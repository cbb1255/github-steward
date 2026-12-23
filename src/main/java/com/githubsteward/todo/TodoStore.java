package com.githubsteward.todo;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface TodoStore extends JpaRepository<Todo, Long> {
    List<Todo> findAllByRunIdOrderByIdAsc(long runId);
}
