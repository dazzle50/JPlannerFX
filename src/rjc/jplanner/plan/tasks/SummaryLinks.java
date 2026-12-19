/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.tasks;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.function.IntFunction;

import rjc.jplanner.plan.PlanValidationFailure.InvalidInput;
import rjc.jplanner.plan.PlanValidationFailure.InvalidStructure;

/*************************************************************************************************/
/************************ Captured summary links and projected dependency order ******************/
/*************************************************************************************************/

public final class SummaryLinks
{
  // a link keeps its original endpoints for boundary validation and diagnostics
  public record Link( int source, int target, Dependency dependency )
  {
  }

  // separate source and target nodes avoid expanding a summary link into all leaf pairs
  private static final class Node
  {
    final List<Node> m_next = new ArrayList<>(); // outgoing projected edges
    int              m_incoming;                 // outstanding predecessor count

    /****************************************** connect ********************************************/
    void connect( Node target )
    {
      // add one edge to the projected dependency graph
      m_next.add( target );
      target.m_incoming++;
    }
  }

  private static final String            GRAPH_LIMIT = "There are too many links to check across tasks and summaries. "
      + "Reduce links or simplify the outline.";                                                                       // preflight graph size error

  private final Map<Integer, List<Task>> m_leaves    = new LinkedHashMap<>();                                          // descendant leaves for linked rows
  private final List<Link>               m_links;                                                                      // summary links in projected graph order
  private final long                     m_graphWork;                                                                  // edges and endpoint memberships checked
  private final TaskHierarchy            m_hierarchy;                                                                  // captured outline
  private final List<Task>               m_tasks;                                                                      // original row identities for the run

  /***************************************** constructor *****************************************/
  public SummaryLinks( Tasks tasks, TaskHierarchy hierarchy, long edgeLimit )
  {
    // capture and order the links used by scheduling preflight
    this( tasks, hierarchy, edgeLimit, row -> tasks.get( row ).getPredecessors(), true );
  }

  /***************************************** constructor *****************************************/
  private SummaryLinks( List<Task> tasks, TaskHierarchy hierarchy, long edgeLimit,
      IntFunction<Predecessors> predecessorsAt, boolean capture )
  {
    // capture links and validate the projected graph only for plans using summary dependencies
    m_tasks = tasks;
    m_hierarchy = hierarchy;
    var rows = new IdentityHashMap<Task, Integer>();
    int lastRow = hierarchy.getSubtreeEndIndex( 0 );
    for ( int row = 0; row <= lastRow; row++ )
      if ( row == 0 || hierarchy.getParentIndex( row ) >= 0 )
      {
        Task task = tasks.get( row );
        if ( rows.put( task, row ) != null )
          throw new InvalidStructure( "Task " + row + " is repeated. Remove the duplicate row." );
      }

    var links = new ArrayList<Link>();
    boolean hasSummaryLinks = false;
    for ( int target = 0; target <= lastRow; target++ )
    {
      if ( target != 0 && hierarchy.getParentIndex( target ) < 0 )
        continue;
      var predecessors = predecessorsAt.apply( target );
      if ( predecessors == null )
        continue;
      for ( int index = 0; index < predecessors.size(); index++ )
      {
        Dependency dependency = predecessors.get( index );
        Integer source = dependency == null ? null : rows.get( dependency.task );
        if ( source == null )
          throw new InvalidStructure( "Task " + target + " links to a blank or missing task." );
        hierarchy.checkDependencyEndpoints( source, target );
        if ( !hierarchy.hasChildren( source ) && !hierarchy.hasChildren( target ) )
          continue;
        if ( dependency.type == null )
          throw new InvalidInput( "Task " + target + ": Choose a link type in Predecessors." );
        if ( dependency.lagUnit == null )
          throw new InvalidInput( "Task " + target + ": Choose a time unit for the link offset." );
        hasSummaryLinks = true;
        if ( capture )
        {
          if ( links.size() >= edgeLimit )
            throw new InvalidInput( GRAPH_LIMIT );
          links.add( new Link( source, target, dependency ) );
        }
      }
    }
    if ( !hasSummaryLinks )
    {
      m_links = List.of();
      m_graphWork = 0;
      return;
    }

    // send target edges down the outline and source edges up from the leaves
    var inputs = new LinkedHashMap<Integer, Node>();
    var outputs = new LinkedHashMap<Integer, Node>();
    var leafRows = new TreeMap<Integer, Task>();
    var nodes = new ArrayList<Node>();
    long edges = 0;
    for ( int row = 1; row <= lastRow; row++ )
    {
      int parent = hierarchy.getParentIndex( row );
      if ( parent < 0 )
        continue;
      Node input = new Node();
      Node output = hierarchy.hasChildren( row ) ? new Node() : input;
      inputs.put( row, input );
      outputs.put( row, output );
      nodes.add( input );
      if ( output != input )
        nodes.add( output );
      else if ( capture )
        leafRows.put( row, tasks.get( row ) );
      if ( parent > 0 )
      {
        inputs.get( parent ).connect( input );
        output.connect( outputs.get( parent ) );
        edges += 2;
      }
    }

    for ( int row : inputs.keySet() )
    {
      var predecessors = predecessorsAt.apply( row );
      if ( predecessors == null )
        continue;
      for ( int index = 0; index < predecessors.size(); index++ )
      {
        if ( ++edges > edgeLimit )
          throw new InvalidInput( GRAPH_LIMIT );
        int source = rows.get( predecessors.get( index ).task );
        outputs.get( source ).connect( inputs.get( row ) );
      }
    }

    var ready = new ArrayDeque<Node>();
    for ( Node node : nodes )
      if ( node.m_incoming == 0 )
        ready.addLast( node );
    var order = capture ? new IdentityHashMap<Node, Integer>() : null;
    int processed = 0;
    while ( !ready.isEmpty() )
    {
      Node node = ready.removeFirst();
      if ( capture )
        order.put( node, processed );
      processed++;
      for ( Node successor : node.m_next )
        if ( --successor.m_incoming == 0 )
          ready.addLast( successor );
    }
    if ( processed != nodes.size() )
      throw new InvalidStructure( dependencyLoop( nodes, inputs, outputs ) );

    if ( !capture )
    {
      m_links = List.of();
      m_graphWork = 0;
      return;
    }

    links.sort( Comparator.comparingInt( ( Link link ) -> order.get( outputs.get( link.source() ) ) )
        .thenComparingInt( Link::target ) );
    for ( Link link : links )
    {
      m_leaves.computeIfAbsent( link.source(),
          row -> List.copyOf( leafRows.subMap( row, true, hierarchy.getSubtreeEndIndex( row ), true ).values() ) );
      m_leaves.computeIfAbsent( link.target(),
          row -> List.copyOf( leafRows.subMap( row, true, hierarchy.getSubtreeEndIndex( row ), true ).values() ) );
    }
    for ( List<Task> leaves : m_leaves.values() )
      if ( ( edges += leaves.size() ) > edgeLimit )
        throw new InvalidInput( GRAPH_LIMIT );
    m_links = List.copyOf( links );
    m_graphWork = edges;
  }

  /**************************************** dependencyLoop **************************************/
  private static String dependencyLoop( List<Node> nodes, Map<Integer, Node> inputs, Map<Integer, Node> outputs )
  {
    // follow one unprocessed predecessor per node to find an actual loop in the projected graph
    var predecessors = new IdentityHashMap<Node, Node>();
    for ( Node node : nodes )
      if ( node.m_incoming > 0 )
        for ( Node successor : node.m_next )
          if ( successor.m_incoming > 0 )
            predecessors.putIfAbsent( successor, node );

    Node current = nodes.stream().filter( node -> node.m_incoming > 0 ).findFirst().orElseThrow();
    var positions = new IdentityHashMap<Node, Integer>();
    while ( !positions.containsKey( current ) )
    {
      positions.put( current, positions.size() );
      current = predecessors.get( current );
    }

    // report each row at most once, even when both of its projected nodes are in the loop
    int first = positions.get( current );
    int count = 0;
    boolean includesSummary = false;
    var rows = new StringJoiner( ", " );
    for ( int row : inputs.keySet() )
    {
      Node input = inputs.get( row );
      Node output = outputs.get( row );
      if ( positions.getOrDefault( input, -1 ) >= first || positions.getOrDefault( output, -1 ) >= first )
      {
        includesSummary |= input != output;
        if ( ++count <= 5 )
          rows.add( Integer.toString( row ) );
      }
    }
    if ( count == 1 && !includesSummary )
      return "Task " + rows + " forms a dependency loop with itself. Remove that link.";
    if ( count > 5 )
      rows.add( "and " + ( count - 5 ) + " more" );
    return ( includesSummary ? "Summary links" : "Task links" ) + " form a dependency loop involving tasks " + rows
        + ". Review their predecessor links.";
  }

  /****************************************** validate *******************************************/
  static void validate( List<Task> tasks, TaskHierarchy hierarchy, IntFunction<Predecessors> predecessorsAt )
  {
    // check the same projected graph as preflight without storing descendant leaf lists
    for ( int row = 1; row <= hierarchy.getSubtreeEndIndex( 0 ); row++ )
      if ( hierarchy.hasChildren( row ) )
      {
        new SummaryLinks( tasks, hierarchy, Long.MAX_VALUE, predecessorsAt, false );
        return;
      }
  }

  /******************************************* links *********************************************/
  public List<Link> links()
  {
    // return summary links in dependency order
    return m_links;
  }

  /***************************************** graphWork *******************************************/
  public long graphWork()
  {
    // count projected edges and captured endpoint memberships
    return m_graphWork;
  }

  /***************************************** hierarchy *******************************************/
  public TaskHierarchy hierarchy()
  {
    // expose the outline used for graph projection
    return m_hierarchy;
  }

  /******************************************* task **********************************************/
  public Task task( int row )
  {
    // use the original task identities during synchronous scheduling
    return m_tasks.get( row );
  }

  /******************************************* leaves ********************************************/
  public List<Task> leaves( int root )
  {
    // return the captured descendant leaves, including a leaf endpoint itself
    return m_leaves.get( root );
  }

  /******************************************** text *********************************************/
  public String text( Link link )
  {
    // identify the original summary link in the same notation as the predecessor column
    var text = new StringBuilder();
    link.dependency().appendTo( text, link.source(), false );
    return "summary link " + text + " on task " + link.target();
  }
}
